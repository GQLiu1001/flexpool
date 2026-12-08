package com.flexpool.core.monitor;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToDoubleFunction;

/**
 * 基于 Micrometer 的线程池指标采集器（对接 Actuator / Prometheus / Grafana）。
 * <p>
 * 核心设计：
 * 1. 使用 {@link ConcurrentHashMap} 强引用缓存每个线程池首次采集的 {@link ThreadPoolRuntimeInfo} 对象；
 * 2. 首次出现时一次性注册 10 个 {@link Gauge} 指标（带 {@code flexpool.id} 与 {@code application.name} 标签）；
 * 3. 后续周期采集时仅通过 {@link ThreadPoolRuntimeInfo#updateFrom} 原地更新字段值，
 *    避免对象被 GC 回收导致 Micrometer 弱引用失效返回 {@code NaN}，也不重复注册指标。
 */
public class MicrometerFlexPoolMonitorCollector implements FlexPoolMonitorCollector {

    public static final String METRIC_PREFIX = "flexpool";
    public static final String POOL_ID_TAG = "flexpool.id";
    public static final String APP_NAME_TAG = "application.name";

    private final MeterRegistry meterRegistry;
    private final String applicationName;

    /** 强引用缓存：保证 Micrometer Gauge 绑定的对象不会被 GC 回收 */
    private final Map<String, ThreadPoolRuntimeInfo> runtimeInfoCache = new ConcurrentHashMap<>();

    public MicrometerFlexPoolMonitorCollector(MeterRegistry meterRegistry, String applicationName) {
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry must not be null");
        this.applicationName = (applicationName == null || applicationName.isBlank()) ? "unknown" : applicationName;
    }

    @Override
    public void collect(ThreadPoolRuntimeInfo runtimeInfo) {
        if (runtimeInfo == null || runtimeInfo.getThreadPoolId() == null) {
            return;
        }
        // 1. String threadPoolId = runtimeInfo.getThreadPoolId();
        String threadPoolId = runtimeInfo.getThreadPoolId();
        // 2. ThreadPoolRuntimeInfo existing = runtimeInfoCache.putIfAbsent(threadPoolId, runtimeInfo);
        ThreadPoolRuntimeInfo existing = runtimeInfoCache.putIfAbsent(threadPoolId, runtimeInfo);
        // 3. 若 existing == null（说明首次出现且已放入缓存），调用 registerAllGauges(threadPoolId, runtimeInfo)；
        if (existing == null) {
            registerAllGauges(threadPoolId, runtimeInfo);
        }else {
            // 否则调用 existing.updateFrom(runtimeInfo) 原地更新缓存对象里的最新指标值。
            existing.updateFrom(runtimeInfo);
        }
    }

    private void registerAllGauges(String threadPoolId, ThreadPoolRuntimeInfo target) {
        Tags tags = Tags.of(POOL_ID_TAG, threadPoolId, APP_NAME_TAG, applicationName);

        // 线程池核心指标
        registerGauge("core.size", "Core thread pool size", tags, target, ThreadPoolRuntimeInfo::getCorePoolSize);
        registerGauge("maximum.size", "Maximum thread pool size", tags, target, ThreadPoolRuntimeInfo::getMaximumPoolSize);
        registerGauge("current.size", "Current thread pool size", tags, target, ThreadPoolRuntimeInfo::getCurrentPoolSize);
        registerGauge("largest.size", "Largest thread pool size ever reached", tags, target, ThreadPoolRuntimeInfo::getLargestPoolSize);
        registerGauge("active.size", "Active threads executing tasks", tags, target, ThreadPoolRuntimeInfo::getActivePoolSize);

        // 阻塞队列指标
        registerGauge("queue.size", "Current queued tasks count", tags, target, ThreadPoolRuntimeInfo::getWorkQueueSize);
        registerGauge("queue.capacity", "Total queue capacity", tags, target, ThreadPoolRuntimeInfo::getWorkQueueCapacity);
        registerGauge("queue.remaining.capacity", "Remaining queue capacity", tags, target, ThreadPoolRuntimeInfo::getWorkQueueRemainingCapacity);

        // 任务执行与拒绝指标
        registerGauge("completed.task.count", "Completed tasks count", tags, target, ThreadPoolRuntimeInfo::getCompletedTaskCount);
        registerGauge("reject.count", "Rejected tasks count", tags, target, ThreadPoolRuntimeInfo::getRejectCount);
    }

    private void registerGauge(String suffix,
                               String description,
                               Tags tags,
                               ThreadPoolRuntimeInfo target,
                               ToDoubleFunction<ThreadPoolRuntimeInfo> valueFunction) {

        // 将指标注册到 meterRegistry 中。
        Gauge.builder(METRIC_PREFIX + "." + suffix, target, valueFunction)
             .description(description)
             .tags(tags)
             .register(meterRegistry);
    }
}
