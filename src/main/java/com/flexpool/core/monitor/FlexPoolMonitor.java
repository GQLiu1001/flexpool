package com.flexpool.core.monitor;

import com.flexpool.config.FlexPoolProperties;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.ThreadPoolExecutorHolder;
import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 动态线程池定时监控采集调度器。
 * <p>
 * 按 {@code flexpool.monitor.enable} 开关控制是否启动；开启后使用单线程守护调度器
 * 按 {@code scheduleWithFixedDelay} 周期性采集全部注册线程池的 {@link ThreadPoolRuntimeInfo}，
 * 并分发给所有注册的 {@link FlexPoolMonitorCollector}。
 */
@Slf4j
public class FlexPoolMonitor {

    private static final long DEFAULT_COLLECT_INTERVAL_SECONDS = 10L;

    private final FlexPoolProperties.MonitorConfig monitorConfig;
    private final List<FlexPoolMonitorCollector> collectors;
    // JDK 并发包自带的“定时任务线程池” 作为守护线程的线程池的载体
    private ScheduledExecutorService scheduler;

    public FlexPoolMonitor(FlexPoolProperties.MonitorConfig monitorConfig,
                           List<FlexPoolMonitorCollector> collectors) {
        this.monitorConfig = monitorConfig == null ? new FlexPoolProperties.MonitorConfig() : monitorConfig;
        this.collectors = collectors == null ? List.of() : List.copyOf(collectors);
    }

    /**
     * 由 Spring @Bean(initMethod = "start") 自动调用：仅在 monitor.enable=true 时启动调度线程。
     */
    public void start() {
        if (!Boolean.TRUE.equals(monitorConfig.getEnable())) {
            return;
        }
        long interval = (monitorConfig.getCollectInterval() != null && monitorConfig.getCollectInterval() > 0)
                ? monitorConfig.getCollectInterval()
                : DEFAULT_COLLECT_INTERVAL_SECONDS;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "flexpool-monitor");
            thread.setDaemon(true);
            return thread;
        });
        this.scheduler.scheduleWithFixedDelay(this::collectOnce, interval, interval, TimeUnit.SECONDS);
    }

    /**
     * 由 Spring @Bean(destroyMethod = "stop") 自动调用：优雅关闭定时调度器。
     */
    public void stop() {
        if (scheduler != null && !scheduler.isShutdown()) {
            scheduler.shutdown();
        }
    }

    /** 暴露运行状态，方便单元测试断言开关关闭时未启动调度器 */
    public boolean isRunning() {
        return scheduler != null && !scheduler.isShutdown();
    }

    /**
     * 执行一次全量线程池指标采集并分发给所有 Collector（设为 public 方便单测直接调用）。
     */
    public void collectOnce() {
        // 1. 外层 try { ... } catch (Throwable t) { log.error(...); } 兜底保护调度线程不崩溃；
        try {
            // 2. 遍历 FlexPoolRegistry.getAllHolders()，调用 ThreadPoolRuntimeInfo.from(holder) 采集快照；
            for (ThreadPoolExecutorHolder holder : FlexPoolRegistry.getAllHolders()) {
                ThreadPoolRuntimeInfo info = ThreadPoolRuntimeInfo.from(holder);
                for (FlexPoolMonitorCollector collector : collectors) {
                    // 3. 遍历 collectors 逐个调用 collector.collect(runtimeInfo)，每个 collector 内部独立 try-catch 做故障隔离。
                    try {
                        collector.collect(info);
                    } catch (Throwable t) {
                        log.error(t.getMessage(), t);
                    }
                }

            }
        } catch (Throwable t) {
            log.error(t.getMessage(), t);
        }
    }
}
