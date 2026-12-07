package com.flexpool;

import com.flexpool.config.FlexPoolAutoConfiguration;
import com.flexpool.config.FlexPoolProperties;
import com.flexpool.config.annotation.DynamicThreadPool;
import com.flexpool.config.annotation.EnableFlexPool;
import com.flexpool.config.refresher.AbstractFlexPoolConfigRefresher;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.FlexThreadPoolExecutor;
import com.flexpool.core.executor.support.ResizableCapacityLinkedBlockingQueue;
import com.flexpool.core.toolkit.FlexThreadPoolBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 模板方法模式 + Spring 事件驱动热刷新验收测试。
 */
class AbstractFlexPoolConfigRefresherTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(FlexPoolAutoConfiguration.class));

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.getAllHolders().forEach(h -> h.getExecutor().shutdownNow());
        FlexPoolRegistry.clear();
    }

    /**
     * 模拟一个具体的配置中心子类（如 Nacos / Apollo / 本地文件监听）：
     * 只需实现 registerListener()，收到推送时回调父类 refreshThreadPoolProperties(yaml)。
     */
    static class InMemoryRefresherHandler extends AbstractFlexPoolConfigRefresher {

        final List<String> lifecycleSteps = new ArrayList<>();

        private InMemoryRefresherHandler(FlexPoolProperties properties, ApplicationEventPublisher eventPublisher) {
            super(properties, eventPublisher);
        }

        @Override
        protected void beforeRegister() {
            lifecycleSteps.add("beforeRegister");
        }

        @Override
        protected void registerListener() {
            lifecycleSteps.add("registerListener");
        }

        @Override
        protected void afterRegister() {
            lifecycleSteps.add("afterRegister");
        }

        /** 模拟远程配置中心推送最新 YAML */
        void simulateRemotePush(String yamlContent) {
            refreshThreadPoolProperties(yamlContent);
        }
    }

    @EnableFlexPool
    @Configuration(proxyBeanMethods = false)
    static class TestAppConfig {

        @Bean
        @DynamicThreadPool
        public ThreadPoolExecutor templatePool() {
            return FlexThreadPoolBuilder.builder()
                    .dynamicPool()
                    .threadPoolId("template-pool")
                    .corePoolSize(2)
                    .maximumPoolSize(4)
                    .queueCapacity(20)
                    .build();
        }

        @Bean
        public InMemoryRefresherHandler inMemoryRefresherHandler(FlexPoolProperties properties,
                                                                 ApplicationEventPublisher eventPublisher) {
            return new InMemoryRefresherHandler(properties, eventPublisher);
        }
    }

    @Test
    void shouldExecuteTemplateLifecycleInOrder() throws Exception {
        InMemoryRefresherHandler handler = new InMemoryRefresherHandler(new FlexPoolProperties(), event -> {});
        handler.run(null);
        assertEquals(List.of("beforeRegister", "registerListener", "afterRegister"), handler.lifecycleSteps);
    }

    @Test
    void shouldParseYamlAndPublishEventToRefreshThreadPool() {
        contextRunner
                .withUserConfiguration(TestAppConfig.class)
                .withPropertyValues(
                        "flexpool.executors[0].thread-pool-id=template-pool",
                        "flexpool.executors[0].core-pool-size=2",
                        "flexpool.executors[0].maximum-pool-size=4",
                        "flexpool.executors[0].queue-capacity=20"
                )
                .run(context -> {
                    assertNull(context.getStartupFailure(), () -> "Context failed: " + context.getStartupFailure());

                    InMemoryRefresherHandler handler = context.getBean(InMemoryRefresherHandler.class);
                    handler.run(null);
                    assertEquals(List.of("beforeRegister", "registerListener", "afterRegister"), handler.lifecycleSteps);

                    String updatedYaml = """
                            flexpool:
                              executors:
                                - thread-pool-id: template-pool
                                  core-pool-size: 6
                                  maximum-pool-size: 12
                                  queue-capacity: 100
                                  rejected-handler: CallerRunsPolicy
                            """;

                    // 模拟配置源收到变更并回调父类公共刷新方法 -> 发布 Spring 事件 -> FlexPoolRefresher 监听并热更新
                    handler.simulateRemotePush(updatedYaml);

                    FlexThreadPoolExecutor pool = context.getBean("templatePool", FlexThreadPoolExecutor.class);
                    assertEquals(6, pool.getCorePoolSize());
                    assertEquals(12, pool.getMaximumPoolSize());
                    assertEquals(100, ((ResizableCapacityLinkedBlockingQueue<?>) pool.getQueue()).getCapacity());
                    assertInstanceOf(ThreadPoolExecutor.CallerRunsPolicy.class, pool.getRejectedExecutionHandler());
                });
    }
}
