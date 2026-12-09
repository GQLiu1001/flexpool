package com.flexpool;

import com.flexpool.config.FlexPoolAutoConfiguration;
import com.flexpool.config.annotation.DynamicThreadPool;
import com.flexpool.config.annotation.EnableFlexPool;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.FlexThreadPoolExecutor;
import com.flexpool.core.toolkit.FlexThreadPoolBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 线程池优雅停机（任务防丢失 + Spring 自动销毁推断）验收测试。
 */
class FlexPoolGracefulShutdownTest {

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.getAllHolders().forEach(h -> h.getExecutor().shutdownNow());
        FlexPoolRegistry.clear();
    }

    @Test
    void shouldWaitForInFlightTasksToCompleteOnShutdown() throws Exception {
        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("graceful-wait-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(10)
                .awaitTerminationMillis(2_000L)
                .build();

        AtomicBoolean taskCompleted = new AtomicBoolean(false);
        CountDownLatch taskStarted = new CountDownLatch(1);

        pool.execute(() -> {
            taskStarted.countDown();
            try {
                Thread.sleep(150);
                taskCompleted.set(true);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(taskStarted.await(2, TimeUnit.SECONDS));

        // 触发优雅关闭：应等待 150ms 的在途任务执行完毕后再返回
        pool.shutdown();

        assertTrue(taskCompleted.get(), "In-flight task should finish before shutdown returns");
        assertTrue(pool.isTerminated());
    }

    @Test
    void shouldReturnPromptlyWhenAwaitTerminationTimesOut() throws Exception {
        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("graceful-timeout-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(10)
                .awaitTerminationMillis(100L)
                .build();

        CountDownLatch taskStarted = new CountDownLatch(1);
        CountDownLatch releaseTask = new CountDownLatch(1);

        try {
            pool.execute(() -> {
                taskStarted.countDown();
                try {
                    releaseTask.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(taskStarted.await(2, TimeUnit.SECONDS));

            long start = System.currentTimeMillis();
            pool.shutdown();
            long elapsed = System.currentTimeMillis() - start;

            // 最多等待 ~100ms 超时返回，不会无限卡死
            assertTrue(pool.isShutdown());
            assertFalse(pool.isTerminated());
            assertTrue(elapsed < 1_000L, "Shutdown should return after timeout, elapsed=" + elapsed + "ms");
        } finally {
            releaseTask.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void shouldAutomaticallyInvokeGracefulShutdownWhenSpringContextCloses() {
        AtomicBoolean taskCompleted = new AtomicBoolean(false);
        CountDownLatch taskStarted = new CountDownLatch(1);

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(FlexPoolAutoConfiguration.class))
                .withUserConfiguration(GracefulAppConfig.class)
                .withPropertyValues(
                        "flexpool.executors[0].thread-pool-id=spring-graceful-pool",
                        "flexpool.executors[0].core-pool-size=1",
                        "flexpool.executors[0].maximum-pool-size=1",
                        "flexpool.executors[0].queue-capacity=10"
                )
                .run(context -> {
                    assertNull(context.getStartupFailure(), () -> "Context failed: " + context.getStartupFailure());
                    FlexThreadPoolExecutor pool = context.getBean("springGracefulPool", FlexThreadPoolExecutor.class);
                    pool.execute(() -> {
                        taskStarted.countDown();
                        try {
                            Thread.sleep(150);
                            taskCompleted.set(true);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
                    assertTrue(taskStarted.await(2, TimeUnit.SECONDS));
                    // 离开 run() 回调时 ApplicationContextRunner 会自动 close() Spring 容器，
                    // 触发 Spring 默认销毁方法推断 -> 自动调用 FlexThreadPoolExecutor#shutdown()
                });

        assertTrue(taskCompleted.get(), "Spring context close should wait for in-flight task via shutdown()");
    }

    @EnableFlexPool
    @Configuration(proxyBeanMethods = false)
    static class GracefulAppConfig {

        @Bean
        @DynamicThreadPool
        public ThreadPoolExecutor springGracefulPool() {
            return FlexThreadPoolBuilder.builder()
                    .dynamicPool()
                    .threadPoolId("spring-graceful-pool")
                    .corePoolSize(1)
                    .maximumPoolSize(1)
                    .queueCapacity(10)
                    .awaitTerminationMillis(2_000L)
                    .build();
        }
    }
}
