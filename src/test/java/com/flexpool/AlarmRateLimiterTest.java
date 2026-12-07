package com.flexpool;

import com.flexpool.core.alarm.AlarmRateLimiter;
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
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 固定时间窗口告警频率限制器验收测试。
 */
class AlarmRateLimiterTest {

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.getAllHolders().forEach(h -> h.getExecutor().shutdownNow());
        FlexPoolRegistry.clear();
    }

    @Test
    void shouldSuppressDuplicateAlarmWithinWindowAndAllowAfterExpiry() {
        AtomicLong fakeClock = new AtomicLong(1_000_000L);
        AlarmRateLimiter limiter = new AlarmRateLimiter(fakeClock::get);

        // 首次触发放行
        assertTrue(limiter.allowAlarm("order-pool", "CAPACITY", 5));

        // 1 分钟后（未满 5 分钟）抑制
        fakeClock.addAndGet(60_000L);
        assertFalse(limiter.allowAlarm("order-pool", "CAPACITY", 5));

        // 距离首次 4 分 59.999 秒仍抑制
        fakeClock.set(1_000_000L + 5 * 60_000L - 1);
        assertFalse(limiter.allowAlarm("order-pool", "CAPACITY", 5));

        // 刚好满 5 分钟重新放行
        fakeClock.set(1_000_000L + 5 * 60_000L);
        assertTrue(limiter.allowAlarm("order-pool", "CAPACITY", 5));

        // 刚放行后立刻再次触发被抑制
        fakeClock.addAndGet(1_000L);
        assertFalse(limiter.allowAlarm("order-pool", "CAPACITY", 5));
    }

    @Test
    void shouldIsolateRateLimitByPoolIdAndAlarmType() {
        AtomicLong fakeClock = new AtomicLong(1_000_000L);
        AlarmRateLimiter limiter = new AlarmRateLimiter(fakeClock::get);

        assertTrue(limiter.allowAlarm("pool-a", "CAPACITY", 5));
        // 同线程池、不同告警类型互不干扰
        assertTrue(limiter.allowAlarm("pool-a", "ACTIVITY", 5));
        // 不同线程池、同告警类型互不干扰
        assertTrue(limiter.allowAlarm("pool-b", "CAPACITY", 5));
        // 同线程池、同告警类型在窗口内被抑制
        assertFalse(limiter.allowAlarm("pool-a", "CAPACITY", 5));
    }

    @Test
    void shouldSuppressRepeatedAlarmsInCheckerUntilIntervalExpires() throws Exception {
        AtomicLong fakeClock = new AtomicLong(1_000_000L);
        AlarmRateLimiter limiter = new AlarmRateLimiter(fakeClock::get);
        List<FlexPoolAlarmMessage> received = new ArrayList<>();
        FlexPoolAlarmChecker checker = new FlexPoolAlarmChecker(List.of(received::add), limiter);

        FlexThreadPoolExecutor pool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("storm-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(5)
                .build();

        ThreadPoolExecutorProperties props = ThreadPoolExecutorProperties.builder()
                .threadPoolId("storm-pool")
                .corePoolSize(1)
                .maximumPoolSize(1)
                .queueCapacity(5)
                .notify(new ThreadPoolExecutorProperties.NotifyConfig(null, 5))
                .alarm(new ThreadPoolExecutorProperties.AlarmConfig(true, 101, 80))
                .build();
        FlexPoolRegistry.putHolder("storm-pool", pool, props);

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

            // 5 分钟窗口内连续巡检 3 次，只应发出 1 条告警
            checker.checkAlarm();
            fakeClock.addAndGet(5_000L);
            checker.checkAlarm();
            fakeClock.addAndGet(5_000L);
            checker.checkAlarm();
            assertEquals(1, received.size());

            // 拨快时钟超过 5 分钟，再次巡检恢复发出第 2 条告警
            fakeClock.addAndGet(5 * 60_000L);
            checker.checkAlarm();
            assertEquals(2, received.size());
        } finally {
            release.countDown();
        }
    }
}
