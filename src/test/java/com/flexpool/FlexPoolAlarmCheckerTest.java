package com.flexpool;

import com.flexpool.core.alarm.FlexPoolAlarmChecker;
import com.flexpool.core.alarm.FlexPoolAlarmMessage;
import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.FlexThreadPoolExecutor;
import com.flexpool.core.toolkit.FlexThreadPoolBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 线程池阈值告警检查器验收测试。
 */
class FlexPoolAlarmCheckerTest {

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.getAllHolders().forEach(h -> h.getExecutor().shutdownNow());
        FlexPoolRegistry.clear();
    }

    @Test
    void shouldTriggerCapacityAlarmWhenQueueUsageReachesThreshold() throws Exception {
        List<FlexPoolAlarmMessage> received = new ArrayList<>();
        FlexPoolAlarmChecker checker = new FlexPoolAlarmChecker(received::add);

        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("capacity-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(10)
                .build();

        ThreadPoolExecutorProperties props = ThreadPoolExecutorProperties.builder()
                .threadPoolId("capacity-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(10)
                .alarm(new ThreadPoolExecutorProperties.AlarmConfig(true, 80, 101))
                .build();
        FlexPoolRegistry.putHolder("capacity-pool", pool, props);

        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        try {
            // 占住唯一工作线程，让后续 8 个任务稳稳排在容量为 10 的队列中（使用率 80%）
            pool.execute(() -> {
                workerStarted.countDown();
                try {
                    releaseWorker.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(workerStarted.await(2, TimeUnit.SECONDS));

            for (int i = 0; i < 8; i++) {
                pool.execute(() -> {});
            }

            checker.checkAlarm();

            assertEquals(1, received.size());
            FlexPoolAlarmMessage alarm = received.getFirst();
            assertEquals("CAPACITY", alarm.getAlarmType());
            assertEquals("capacity-pool", alarm.getThreadPoolId());
            assertEquals(80, alarm.getCurrentRate());
            assertEquals(80, alarm.getThreshold());
            assertEquals(8, alarm.getWorkQueueSize());
            assertEquals(10, alarm.getWorkQueueCapacity());
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void shouldTriggerActivityAlarmWhenActiveRateReachesThreshold() throws Exception {
        List<FlexPoolAlarmMessage> received = new ArrayList<>();
        FlexPoolAlarmChecker checker = new FlexPoolAlarmChecker(received::add);

        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("activity-pool")
                .corePoolSize(2)
                .maximumPoolSize(2)
                .queueCapacity(10)
                .build();

        ThreadPoolExecutorProperties props = ThreadPoolExecutorProperties.builder()
                .threadPoolId("activity-pool")
                .corePoolSize(2)
                .maximumPoolSize(2)
                .queueCapacity(10)
                .alarm(new ThreadPoolExecutorProperties.AlarmConfig(true, 80, 80))
                .build();
        FlexPoolRegistry.putHolder("activity-pool", pool, props);

        CountDownLatch workersStarted = new CountDownLatch(2);
        CountDownLatch releaseWorkers = new CountDownLatch(1);
        try {
            for (int i = 0; i < 2; i++) {
                pool.execute(() -> {
                    workersStarted.countDown();
                    try {
                        releaseWorkers.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            assertTrue(workersStarted.await(2, TimeUnit.SECONDS));

            checker.checkAlarm();

            assertEquals(1, received.size());
            FlexPoolAlarmMessage alarm = received.getFirst();
            assertEquals("ACTIVITY", alarm.getAlarmType());
            assertEquals("activity-pool", alarm.getThreadPoolId());
            assertEquals(100, alarm.getCurrentRate());
            assertEquals(80, alarm.getThreshold());
            assertEquals(2, alarm.getActivePoolSize());
        } finally {
            releaseWorkers.countDown();
        }
    }

    @Test
    void shouldSkipAlarmWhenAlarmDisabled() throws Exception {
        List<FlexPoolAlarmMessage> received = new ArrayList<>();
        FlexPoolAlarmChecker checker = new FlexPoolAlarmChecker(received::add);

        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("silent-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(5)
                .build();

        ThreadPoolExecutorProperties props = ThreadPoolExecutorProperties.builder()
                .threadPoolId("silent-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(5)
                .alarm(new ThreadPoolExecutorProperties.AlarmConfig(false, 10, 10))
                .build();
        FlexPoolRegistry.putHolder("silent-pool", pool, props);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            pool.execute(() -> {
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));

            checker.checkAlarm();
            assertTrue(received.isEmpty());
        } finally {
            release.countDown();
        }
    }

    @Test
    void shouldNotPropagateExceptionWhenNotifierFails() throws Exception {
        FlexPoolAlarmChecker checker = new FlexPoolAlarmChecker(msg -> {
            throw new RuntimeException("simulated notifier outage");
        });

        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("faulty-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(5)
                .build();

        ThreadPoolExecutorProperties props = ThreadPoolExecutorProperties.builder()
                .threadPoolId("faulty-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(5)
                .alarm(new ThreadPoolExecutorProperties.AlarmConfig(true, 10, 10))
                .build();
        FlexPoolRegistry.putHolder("faulty-pool", pool, props);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            pool.execute(() -> {
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));

            assertDoesNotThrow(checker::checkAlarm);
        } finally {
            release.countDown();
        }
    }

    @Test
    void shouldDispatchToAllNotifiersWithFaultIsolation() throws Exception {
        List<FlexPoolAlarmMessage> healthyChannelReceived = new ArrayList<>();
        FlexPoolAlarmChecker checker = new FlexPoolAlarmChecker(List.of(
                msg -> {
                    throw new RuntimeException("channel-1 down");
                },
                healthyChannelReceived::add
        ));

        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("multi-channel-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(5)
                .build();

        ThreadPoolExecutorProperties props = ThreadPoolExecutorProperties.builder()
                .threadPoolId("multi-channel-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(5)
                .alarm(new ThreadPoolExecutorProperties.AlarmConfig(true, 80, 80))
                .build();
        FlexPoolRegistry.putHolder("multi-channel-pool", pool, props);

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            pool.execute(() -> {
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(started.await(2, TimeUnit.SECONDS));

            // 通道 1 抛异常不应阻断通道 2 正常收到告警
            assertDoesNotThrow(checker::checkAlarm);
            assertEquals(1, healthyChannelReceived.size());
            assertEquals("ACTIVITY", healthyChannelReceived.getFirst().getAlarmType());
        } finally {
            release.countDown();
        }
    }
}
