package com.flexpool;

import com.flexpool.config.FlexPoolProperties;
import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.FlexThreadPoolExecutor;
import com.flexpool.core.executor.ThreadPoolExecutorHolder;
import com.flexpool.core.monitor.FlexPoolMonitor;
import com.flexpool.core.monitor.ThreadPoolRuntimeInfo;
import com.flexpool.core.toolkit.FlexThreadPoolBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 运行时指标快照与定时监控采集验收测试。
 */
class FlexPoolMonitorTest {

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.getAllHolders().forEach(h -> h.getExecutor().shutdownNow());
        FlexPoolRegistry.clear();
    }

    @Test
    void shouldCaptureCompleteRuntimeInfoSnapshot() throws Exception {
        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("monitor-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(2)
                .rejectedHandler(new ThreadPoolExecutor.AbortPolicy())
                .build();

        ThreadPoolExecutorProperties props = ThreadPoolExecutorProperties.builder()
                .threadPoolId("monitor-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(2)
                .build();
        FlexPoolRegistry.putHolder("monitor-pool", pool, props);
        ThreadPoolExecutorHolder holder = FlexPoolRegistry.getHolder("monitor-pool");

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            // 1 个执行中 + 2 个排队 + 1 个触发拒绝
            pool.execute(() -> {
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));
            pool.execute(() -> {});
            pool.execute(() -> {});
            assertThrows(RejectedExecutionException.class, () -> pool.execute(() -> {}));

            ThreadPoolRuntimeInfo info = ThreadPoolRuntimeInfo.from(holder);
            assertEquals("monitor-pool", info.getThreadPoolId());
            assertEquals(1, info.getCorePoolSize());
            assertEquals(1, info.getMaximumPoolSize());
            assertEquals(1, info.getCurrentPoolSize());
            assertEquals(1, info.getActivePoolSize());
            assertEquals(2, info.getWorkQueueSize());
            assertEquals(0, info.getWorkQueueRemainingCapacity());
            assertEquals(2, info.getWorkQueueCapacity());
            assertEquals("ResizableCapacityLinkedBlockingQueue", info.getWorkQueueName());
            assertEquals("AbortPolicy", info.getRejectedHandlerName());
            assertEquals(1L, info.getRejectCount());
        } finally {
            release.countDown();
        }
    }

    @Test
    void shouldDispatchRuntimeInfoToAllCollectorsWithFaultIsolation() {
        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("dispatch-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .queueCapacity(10)
                .build();
        FlexPoolRegistry.putHolder("dispatch-pool", pool, ThreadPoolExecutorProperties.builder()
                .threadPoolId("dispatch-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .queueCapacity(10)
                .build());

        List<ThreadPoolRuntimeInfo> collected = new ArrayList<>();
        FlexPoolMonitor monitor = new FlexPoolMonitor(
                new FlexPoolProperties.MonitorConfig(),
                List.of(
                        info -> {
                            throw new RuntimeException("collector-1 failed");
                        },
                        collected::add
                )
        );

        assertDoesNotThrow(monitor::collectOnce);
        assertEquals(1, collected.size());
        assertEquals("dispatch-pool", collected.getFirst().getThreadPoolId());
        assertEquals(10, collected.getFirst().getWorkQueueCapacity());
    }

    @Test
    void shouldNotStartSchedulerWhenMonitorDisabled() {
        FlexPoolProperties.MonitorConfig disabled = new FlexPoolProperties.MonitorConfig();
        disabled.setEnable(false);

        FlexPoolMonitor monitor = new FlexPoolMonitor(disabled, List.of());
        monitor.start();
        try {
            assertFalse(monitor.isRunning());
        } finally {
            monitor.stop();
        }
    }
}
