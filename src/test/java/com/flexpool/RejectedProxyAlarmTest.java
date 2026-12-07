package com.flexpool;

import com.flexpool.core.alarm.FlexPoolAlarmChecker;
import com.flexpool.core.alarm.FlexPoolAlarmMessage;
import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.core.executor.FlexPoolRefresher;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.FlexThreadPoolExecutor;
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
 * 拒绝策略 JDK 动态代理计数 + 增量拒绝告警验收测试。
 */
class RejectedProxyAlarmTest {

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.getAllHolders().forEach(h -> h.getExecutor().shutdownNow());
        FlexPoolRegistry.clear();
    }

    @Test
    void shouldCountRejectionsAndPreserveOriginalException() throws Exception {
        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("reject-count-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(1)
                .rejectedHandler(new ThreadPoolExecutor.AbortPolicy())
                .build();

        // 代理的 toString() 应返回真实策略类名而非 $Proxy
        assertEquals("AbortPolicy", pool.getRejectedExecutionHandler().toString());

        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        try {
            // 第 1 个占住唯一工作线程，第 2 个填满容量为 1 的队列
            pool.execute(() -> {
                workerStarted.countDown();
                try {
                    releaseWorker.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(workerStarted.await(2, TimeUnit.SECONDS));
            pool.execute(() -> {});

            // 第 3、4 个任务应触发 AbortPolicy 抛出原始 RejectedExecutionException（而非 InvocationTargetException）
            assertThrows(RejectedExecutionException.class, () -> pool.execute(() -> {}));
            assertThrows(RejectedExecutionException.class, () -> pool.execute(() -> {}));

            assertEquals(2L, pool.getRejectCount().get());
        } finally {
            releaseWorker.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void shouldTriggerRejectAlarmOnlyWhenRejectCountIncreases() throws Exception {
        List<FlexPoolAlarmMessage> received = new ArrayList<>();
        FlexPoolAlarmChecker checker = new FlexPoolAlarmChecker(received::add);

        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("reject-alarm-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(1)
                .rejectedHandler(new ThreadPoolExecutor.AbortPolicy())
                .build();

        // 把活跃度与队列阈值设高，专注验证 REJECT 告警；同时将静默间隔设为 0 以便在毫秒级单测中连续验证两次拒绝增量
        ThreadPoolExecutorProperties props = ThreadPoolExecutorProperties.builder()
                .threadPoolId("reject-alarm-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(1)
                .rejectedHandler("AbortPolicy")
                .notify(new ThreadPoolExecutorProperties.NotifyConfig(null, 0))
                .alarm(new ThreadPoolExecutorProperties.AlarmConfig(true, 101, 101))
                .build();
        FlexPoolRegistry.putHolder("reject-alarm-pool", pool, props);

        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        try {
            pool.execute(() -> {
                workerStarted.countDown();
                try {
                    releaseWorker.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(workerStarted.await(2, TimeUnit.SECONDS));
            pool.execute(() -> {});

            // 1. 触发第 1 次拒绝 -> 首次巡检应发出 REJECT 告警
            assertThrows(RejectedExecutionException.class, () -> pool.execute(() -> {}));
            checker.checkAlarm();
            assertEquals(1, received.size());
            assertEquals("REJECT", received.getFirst().getAlarmType());
            assertEquals(1L, received.getFirst().getRejectCount());
            assertEquals("AbortPolicy", received.getFirst().getRejectedHandlerName());

            // 2. 没有新的拒绝 -> 再次巡检不应重复告警
            checker.checkAlarm();
            assertEquals(1, received.size());

            // 3. 热刷新把拒绝策略切换为 DiscardPolicy，再触发 1 次拒绝 -> 仍能继续计数并触发新告警！
            FlexPoolRefresher refresher = new FlexPoolRefresher();
            assertTrue(refresher.refresh(ThreadPoolExecutorProperties.builder()
                    .threadPoolId("reject-alarm-pool")
                    .rejectedHandler("DiscardPolicy")
                    .alarm(null)
                    .build()));
            assertEquals("DiscardPolicy", pool.getRejectedExecutionHandler().toString());

            assertDoesNotThrow(() -> pool.execute(() -> {}));
            assertEquals(2L, pool.getRejectCount().get());

            checker.checkAlarm();
            assertEquals(2, received.size());
            assertEquals("REJECT", received.get(1).getAlarmType());
            assertEquals(2L, received.get(1).getRejectCount());
            assertEquals("DiscardPolicy", received.get(1).getRejectedHandlerName());
        } finally {
            releaseWorker.countDown();
        }
    }
}
