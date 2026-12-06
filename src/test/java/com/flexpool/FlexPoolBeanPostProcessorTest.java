package com.flexpool;

import com.flexpool.config.FlexPoolAutoConfiguration;
import com.flexpool.config.annotation.DynamicThreadPool;
import com.flexpool.config.annotation.EnableFlexPool;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.FlexThreadPoolExecutor;
import com.flexpool.core.executor.ThreadPoolExecutorHolder;
import com.flexpool.core.toolkit.FlexThreadPoolBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * BeanPostProcessor 自动发现、外部配置覆盖与注册验收测试。
 */
class FlexPoolBeanPostProcessorTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(FlexPoolAutoConfiguration.class));

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.getAllHolders().forEach(h -> h.getExecutor().shutdownNow());
        FlexPoolRegistry.clear();
    }

    @EnableFlexPool
    @Configuration(proxyBeanMethods = false)
    static class SamplePoolsConfig {

        @Bean
        @DynamicThreadPool
        public ThreadPoolExecutor orderNotifyPool() {
            // 本地初始写死 core=2, max=4, AbortPolicy；启动后会被外部配置覆盖成 core=6, max=10, CallerRunsPolicy
            return FlexThreadPoolBuilder.builder()
                    .dynamicPool()
                    .threadPoolId("order-notify-pool")
                    .corePoolSize(2)
                    .maximumPoolSize(4)
                    .keepAliveTime(30L)
                    .rejectedHandler(new ThreadPoolExecutor.AbortPolicy())
                    .build();
        }

        @Bean
        public ThreadPoolExecutor unmanagedPool() {
            // 没标 @DynamicThreadPool：不应被接管，也不应进注册中心
            return FlexThreadPoolBuilder.builder()
                    .dynamicPool()
                    .threadPoolId("unmanaged-pool")
                    .corePoolSize(1)
                    .maximumPoolSize(2)
                    .build();
        }
    }

    @Test
    void shouldDiscoverOverrideAndRegisterOnlyAnnotatedDynamicPools() {
        contextRunner
                .withUserConfiguration(SamplePoolsConfig.class)
                .withPropertyValues(
                        "flexpool.executors[0].thread-pool-id=order-notify-pool",
                        "flexpool.executors[0].core-pool-size=6",
                        "flexpool.executors[0].maximum-pool-size=10",
                        "flexpool.executors[0].keep-alive-time=120",
                        "flexpool.executors[0].allow-core-thread-time-out=true",
                        "flexpool.executors[0].rejected-handler=CallerRunsPolicy"
                )
                .run(context -> {
                    assertNull(context.getStartupFailure(), () -> "Context failed: " + context.getStartupFailure());

                    // 1. 标了 @DynamicThreadPool 的线程池：参数被覆盖（含 newCore=6 > oldMax=4 顺序校验）且已注册
                    FlexThreadPoolExecutor managed = context.getBean("orderNotifyPool", FlexThreadPoolExecutor.class);
                    assertEquals(6, managed.getCorePoolSize());
                    assertEquals(10, managed.getMaximumPoolSize());
                    assertEquals(120L, managed.getKeepAliveTime(TimeUnit.SECONDS));
                    assertTrue(managed.allowsCoreThreadTimeOut());
                    assertInstanceOf(ThreadPoolExecutor.CallerRunsPolicy.class, managed.getRejectedExecutionHandler());

                    ThreadPoolExecutorHolder holder = FlexPoolRegistry.getHolder("order-notify-pool");
                    assertNotNull(holder);
                    assertSame(managed, holder.getExecutor());

                    // 2. 没标 @DynamicThreadPool 的线程池：不被接管
                    assertNull(FlexPoolRegistry.getHolder("unmanaged-pool"));
                    context.getBean("unmanagedPool", ThreadPoolExecutor.class).shutdownNow();
                });
    }
}
