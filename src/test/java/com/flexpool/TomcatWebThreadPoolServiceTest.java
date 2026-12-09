package com.flexpool;

import com.flexpool.config.FlexPoolAutoConfiguration;
import com.flexpool.config.FlexPoolProperties;
import com.flexpool.config.YamlConfigParser;
import com.flexpool.config.annotation.DynamicThreadPool;
import com.flexpool.config.annotation.EnableFlexPool;
import com.flexpool.config.event.FlexPoolConfigUpdateEvent;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.FlexThreadPoolExecutor;
import com.flexpool.core.toolkit.FlexThreadPoolBuilder;
import com.flexpool.web.TomcatWebThreadPoolService;
import com.flexpool.web.WebThreadPoolConfig;
import com.flexpool.web.WebThreadPoolRefreshListener;
import com.flexpool.web.WebThreadPoolState;
import org.apache.tomcat.util.threads.TaskQueue;
import org.apache.tomcat.util.threads.ThreadPoolExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tomcat Web 容器线程池动态调参 + 观察者模式一对多事件刷新验收测试。
 */
class TomcatWebThreadPoolServiceTest {

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.getAllHolders().forEach(h -> h.getExecutor().shutdownNow());
        FlexPoolRegistry.clear();
    }

    @Test
    void shouldSafelyScaleUpScaleDownAndInspectTomcatThreadPool() {
        // 使用真实的 Apache Tomcat ThreadPoolExecutor + TaskQueue
        TaskQueue taskQueue = new TaskQueue(100);
        ThreadPoolExecutor tomcatExecutor = new ThreadPoolExecutor(
                2, 4, 60L, TimeUnit.SECONDS, taskQueue);
        taskQueue.setParent(tomcatExecutor);

        TomcatWebThreadPoolService service = new TomcatWebThreadPoolService(null);
        service.bindExecutor(tomcatExecutor);

        try {
            assertEquals("Tomcat", service.getWebContainerType());

            // 1. 扩容：newCore(16) > oldMax(4)，必须先扩 max 再扩 core，不抛异常
            service.updateThreadPool(WebThreadPoolConfig.builder()
                    .corePoolSize(16)
                    .maximumPoolSize(32)
                    .keepAliveTime(120L)
                    .build());

            WebThreadPoolState scaledUp = service.getRuntimeState();
            assertEquals("Tomcat", scaledUp.getContainerType());
            assertEquals(16, scaledUp.getCorePoolSize());
            assertEquals(32, scaledUp.getMaximumPoolSize());
            assertEquals(120L, scaledUp.getKeepAliveTime());
            assertEquals("TaskQueue", scaledUp.getWorkQueueName());
            assertEquals(100, scaledUp.getWorkQueueCapacity());

            // 2. 缩容：newMax(8) < oldCore(16)，必须先缩 core 再缩 max，不抛异常
            service.updateThreadPool(WebThreadPoolConfig.builder()
                    .corePoolSize(4)
                    .maximumPoolSize(8)
                    .build());

            WebThreadPoolState scaledDown = service.getRuntimeState();
            assertEquals(4, scaledDown.getCorePoolSize());
            assertEquals(8, scaledDown.getMaximumPoolSize());
            // 未传 keepAliveTime 时应保留之前的 120s
            assertEquals(120L, scaledDown.getKeepAliveTime());
        } finally {
            tomcatExecutor.shutdownNow();
        }
    }

    @Test
    void shouldRejectInvalidCoreGreaterThanMaxWithoutCorruptingPool() {
        TaskQueue taskQueue = new TaskQueue(50);
        ThreadPoolExecutor tomcatExecutor = new ThreadPoolExecutor(
                4, 8, 60L, TimeUnit.SECONDS, taskQueue);
        taskQueue.setParent(tomcatExecutor);

        TomcatWebThreadPoolService service = new TomcatWebThreadPoolService(null);
        service.bindExecutor(tomcatExecutor);

        try {
            assertThrows(IllegalArgumentException.class, () ->
                    service.updateThreadPool(WebThreadPoolConfig.builder()
                            .corePoolSize(20)
                            .maximumPoolSize(10)
                            .build()));

            // 校验失败不应破坏原有参数
            assertEquals(4, tomcatExecutor.getCorePoolSize());
            assertEquals(8, tomcatExecutor.getMaximumPoolSize());
        } finally {
            tomcatExecutor.shutdownNow();
        }
    }

    @Test
    void shouldRefreshBothBusinessPoolAndTomcatPoolFromSingleConfigUpdateEvent() {
        TaskQueue taskQueue = new TaskQueue(100);
        ThreadPoolExecutor tomcatExecutor = new ThreadPoolExecutor(4, 8, 60L, TimeUnit.SECONDS, taskQueue);
        taskQueue.setParent(tomcatExecutor);

        try {
            new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(FlexPoolAutoConfiguration.class))
                    .withUserConfiguration(ObserverFanOutAppConfig.class)
                    .withPropertyValues(
                            "flexpool.executors[0].thread-pool-id=biz-pool",
                            "flexpool.executors[0].core-pool-size=2",
                            "flexpool.executors[0].maximum-pool-size=4",
                            "flexpool.executors[0].queue-capacity=20"
                    )
                    .run(context -> {
                        assertNull(context.getStartupFailure(), () -> "Context failed: " + context.getStartupFailure());

                        // 模拟 Tomcat 启动后绑定底层线程池
                        TomcatWebThreadPoolService webService = context.getBean(TomcatWebThreadPoolService.class);
                        webService.bindExecutor(tomcatExecutor);

                        // 一次 YAML 变更同时包含 executors（业务池）与 web（Tomcat 池）
                        String updatedYaml = """
                                flexpool:
                                  web:
                                    core-pool-size: 12
                                    maximum-pool-size: 24
                                    keep-alive-time: 90
                                  executors:
                                    - thread-pool-id: biz-pool
                                      core-pool-size: 6
                                      maximum-pool-size: 12
                                """;
                        FlexPoolProperties parsed = YamlConfigParser.parse(updatedYaml);

                        // 发布 1 次 Spring 事件 -> 观察者 1（FlexPoolRefresher）与观察者 2（WebThreadPoolRefreshListener）同时响应！
                        context.publishEvent(new FlexPoolConfigUpdateEvent(this, parsed));

                        // 验证业务线程池已刷新
                        FlexThreadPoolExecutor bizPool = context.getBean("bizPool", FlexThreadPoolExecutor.class);
                        assertEquals(6, bizPool.getCorePoolSize());
                        assertEquals(12, bizPool.getMaximumPoolSize());

                        // 验证 Tomcat 线程池也同步刷新
                        WebThreadPoolState webState = webService.getRuntimeState();
                        assertEquals(12, webState.getCorePoolSize());
                        assertEquals(24, webState.getMaximumPoolSize());
                        assertEquals(90L, webState.getKeepAliveTime());
                    });
        } finally {
            tomcatExecutor.shutdownNow();
        }
    }

    @EnableFlexPool
    @Configuration(proxyBeanMethods = false)
    static class ObserverFanOutAppConfig {

        @Bean
        @DynamicThreadPool
        public java.util.concurrent.ThreadPoolExecutor bizPool() {
            return FlexThreadPoolBuilder.builder()
                    .dynamicPool()
                    .threadPoolId("biz-pool")
                    .corePoolSize(2)
                    .maximumPoolSize(4)
                    .queueCapacity(20)
                    .build();
        }

        @Bean
        public TomcatWebThreadPoolService tomcatWebThreadPoolService(ApplicationContext ctx) {
            return new TomcatWebThreadPoolService(ctx);
        }
    }
}
