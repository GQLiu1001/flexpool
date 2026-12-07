package com.flexpool.core.alarm;

import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.FlexThreadPoolExecutor;
import com.flexpool.core.executor.ThreadPoolExecutorHolder;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 线程池运行状态定时告警检查器。
 * <p>
 * 使用单线程守护调度器以固定延迟（scheduleWithFixedDelay）每 5 秒巡检所有已注册线程池：
 * 1. 活跃度告警（ACTIVITY）：activeCount / maximumPoolSize >= activeThreshold；
 * 2. 队列负载告警（CAPACITY）：queueSize / (queueSize + remainingCapacity) >= queueThreshold；
 * 3. 拒绝策略告警（REJECT）：currentRejectCount > lastRejectCount。
 */
@Slf4j
public class FlexPoolAlarmChecker {

    /** 默认告警静默间隔（分钟）：未配置 notify.interval 时生效 */
    private static final int DEFAULT_ALARM_INTERVAL_MINUTES = 5;

    /** 支持多通道告警通知器列表（Spring 自动收集容器内所有 FlexPoolAlarmNotifier Bean） */
    private final List<FlexPoolAlarmNotifier> alarmNotifiers;

    /** 固定时间窗口告警频率限制器，防止告警风暴 */
    private final AlarmRateLimiter alarmRateLimiter;

    /** 记录每个线程池上一次巡检时的累计拒绝次数，用于增量对比触发 REJECT 告警 */
    private final Map<String, Long> lastRejectCountMap = new ConcurrentHashMap<>();

    public FlexPoolAlarmChecker(FlexPoolAlarmNotifier alarmNotifier) {
        this(alarmNotifier == null ? List.of() : List.of(alarmNotifier), new AlarmRateLimiter());
    }

    public FlexPoolAlarmChecker(List<FlexPoolAlarmNotifier> alarmNotifiers) {
        this(alarmNotifiers, new AlarmRateLimiter());
    }

    public FlexPoolAlarmChecker(List<FlexPoolAlarmNotifier> alarmNotifiers, AlarmRateLimiter alarmRateLimiter) {
        this.alarmNotifiers = alarmNotifiers == null ? List.of() : List.copyOf(alarmNotifiers);
        this.alarmRateLimiter = alarmRateLimiter == null ? new AlarmRateLimiter() : alarmRateLimiter;
    }

    // 单线程定时任务线程池，专门负责每隔 5 秒在后台跑一次 checkAlarm()
    // 使用 SingleThreadScheduledExecutor 规范一点
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "flexpool-alarm-checker");
        // 设为守护线程，避免应用关闭时阻塞 JVM 退出
        thread.setDaemon(true);
        return thread;
    });

    /**
     * 由 Spring @Bean(initMethod = "start") 自动调用，启动定时巡检。
     */
    public void start() {
        scheduler.scheduleWithFixedDelay(this::checkAlarm, 5, 5, TimeUnit.SECONDS);
    }

    /**
     * 由 Spring @Bean(destroyMethod = "stop") 自动调用，停机时关闭定时调度器。
     */
    public void stop() {
        if (!scheduler.isShutdown()) {
            scheduler.shutdown();
        }
    }

    /**
     * 执行一次全量线程池巡检（设为 public 方便单元测试直接触发）。
     */
    public void checkAlarm() {
        // 1. 外层必须加 try { ... } catch (Throwable t) { log.error(...); }，防止未捕获异常静默终止 ScheduledExecutorService！
        // 2. 从 FlexPoolRegistry.getAllHolders() 获取所有已注册的线程池 holder；
        try {
            Collection<ThreadPoolExecutorHolder> allHolders = FlexPoolRegistry.getAllHolders();
            for (ThreadPoolExecutorHolder holder : allHolders) {
                // 3. 若 holder.getExecutorProperties().getAlarm() 非空且 Boolean.TRUE.equals(alarm.getEnable())，
                if (holder.getExecutorProperties().getAlarm()!=null ){
                    ThreadPoolExecutorProperties.AlarmConfig alarm = holder.getExecutorProperties().getAlarm();
                    if (Boolean.TRUE.equals(alarm.getEnable())) {
                        //    依次调用 checkActiveRate(holder)、checkQueueUsage(holder) 和 checkRejectCount(holder)。
                        checkActiveRate(holder);
                        checkQueueUsage(holder);
                        checkRejectCount(holder);
                    }
                }
            }
        } catch (Throwable e) {
            log.error("FlexPoolAlarmChecker check alarm exception", e);
        }
    }

    /**
     * 检查线程活跃度（activeCount / maximumPoolSize）。
     */
    private void checkActiveRate(ThreadPoolExecutorHolder holder) {
        // 1. 获取 executor.getActiveCount() 与 executor.getMaximumPoolSize()（若 maximumPoolSize <= 0 直接 return 防除 0）；
        int activeCount = holder.getExecutor().getActiveCount();
        int maximumPoolSize = holder.getExecutor().getMaximumPoolSize();
        if (maximumPoolSize <= 0){return;}
        // 2. 计算百分比：int activeRate = (int) Math.round((activeCount * 100.0) / maximumPoolSize);
        int activeRate = (int) Math.round((activeCount * 100.0) / maximumPoolSize);
        // 3. 读取 threshold = holder.getExecutorProperties().getAlarm().getActiveThreshold();
        Integer threshold = holder.getExecutorProperties().getAlarm().getActiveThreshold();
        // 4. 若 threshold != null && activeRate >= threshold，调用 sendAlarmMessage("ACTIVITY", activeRate, threshold, holder)。
        if (threshold != null && activeRate >= threshold){
            sendAlarmMessage("ACTIVITY", activeRate, threshold, holder);
        }
    }

    /**
     * 检查阻塞队列使用率（queueSize / (queueSize + remainingCapacity)）。
     */
    private void checkQueueUsage(ThreadPoolExecutorHolder holder) {
        // 1. 获取 queue = holder.getExecutor().getQueue()，计算 queueSize = queue.size()、
        //    capacity = queueSize + queue.remainingCapacity()（若 capacity <= 0 直接 return 防除 0）；
        BlockingQueue<Runnable> queue = holder.getExecutor().getQueue();
        int size = queue.size();
        int capacity = size + queue.remainingCapacity();
        if (capacity <= 0) {
            return;
        }
        // 2. 计算百分比：int usageRate = (int) Math.round((queueSize * 100.0) / capacity);
        int usageRate = (int) Math.round((size * 100.0) / capacity);
        // 3. 读取 threshold = holder.getExecutorProperties().getAlarm().getQueueThreshold();
        Integer threshold = holder.getExecutorProperties().getAlarm().getQueueThreshold();
        // 4. 若 threshold != null && usageRate >= threshold，调用 sendAlarmMessage("CAPACITY", usageRate, threshold, holder)。
        if (threshold != null && usageRate >= threshold){
            sendAlarmMessage("CAPACITY", usageRate, threshold, holder);
        }
    }

    /**
     * 检查拒绝策略触发次数是否新增（增量对比，避免在拒绝回调中同步发告警拖垮业务线程）。
     */
    private void checkRejectCount(ThreadPoolExecutorHolder holder) {
        // 1. 判断 holder.getExecutor() 是否为 FlexThreadPoolExecutor，不是则直接 return；
        ThreadPoolExecutor executor = holder.getExecutor();
        if(executor instanceof FlexThreadPoolExecutor flexExecutor){
            // 2. 获取 currentRejectCount = flexExecutor.getRejectCount().get()，
            long currentRejectCount = flexExecutor.getRejectCount().get();
            //    以及 lastRejectCount = lastRejectCountMap.getOrDefault(holder.getThreadPoolId(), 0L)；
            Long lastRejectCount = lastRejectCountMap.getOrDefault(holder.getThreadPoolId(), 0L);
            // 3. 若 currentRejectCount > lastRejectCount： 发生了新拒绝
            //    - 调用 sendAlarmMessage("REJECT", 0, 0, holder) 触发拒绝告警；
            if (currentRejectCount > lastRejectCount) {
                sendAlarmMessage("REJECT", 0, 0, holder);
                //    - 更新 lastRejectCountMap.put(holder.getThreadPoolId(), currentRejectCount) 防止下次无新增时重复告警。
                lastRejectCountMap.put(holder.getThreadPoolId(), currentRejectCount);
            }
        }
    }

    /**
     * 先过时间窗口频率限流，放行后再采集带锁运行时快照并广播给所有通知通道。
     */
    private void sendAlarmMessage(String alarmType, int currentRate, int threshold, ThreadPoolExecutorHolder holder) {
        int intervalMinutes = resolveAlarmIntervalMinutes(holder);
        // 限流拦截前置：被抑制时直接返回，避免无意义地调用带 mainLock 锁的线程池统计 API
        if (!alarmRateLimiter.allowAlarm(holder.getThreadPoolId(), alarmType, intervalMinutes)) {
            return;
        }

        ThreadPoolExecutor executor = holder.getExecutor();
        BlockingQueue<Runnable> queue = executor.getQueue();
        int workQueueSize = queue.size();
        int remainingCapacity = queue.remainingCapacity();
        long rejectCount = (executor instanceof FlexThreadPoolExecutor flexExecutor)
                ? flexExecutor.getRejectCount().get()
                : -1L;

        FlexPoolAlarmMessage message = FlexPoolAlarmMessage.builder()
                .alarmType(alarmType)
                .threadPoolId(holder.getThreadPoolId())
                .corePoolSize(executor.getCorePoolSize())
                .maximumPoolSize(executor.getMaximumPoolSize())
                .activePoolSize(executor.getActiveCount())
                .currentPoolSize(executor.getPoolSize())
                .completedTaskCount(executor.getCompletedTaskCount())
                .largestPoolSize(executor.getLargestPoolSize())
                .workQueueName(queue.getClass().getSimpleName())
                .workQueueSize(workQueueSize)
                .workQueueRemainingCapacity(remainingCapacity)
                .workQueueCapacity(workQueueSize + remainingCapacity)
                .rejectedHandlerName(executor.getRejectedExecutionHandler().toString())
                .rejectCount(rejectCount)
                .currentRate(currentRate)
                .threshold(threshold)
                .timestamp(LocalDateTime.now())
                .build();

        // 逐个通知所有告警通道，单通道异常独立隔离，避免一个通道挂掉影响其他通道
        for (FlexPoolAlarmNotifier notifier : alarmNotifiers) {
            try {
                notifier.sendAlarm(message);
            } catch (Throwable t) {
                log.error("Failed to send FlexPool alarm via notifier [{}]", notifier.getClass().getSimpleName(), t);
            }
        }
    }

    private int resolveAlarmIntervalMinutes(ThreadPoolExecutorHolder holder) {
        ThreadPoolExecutorProperties.NotifyConfig notify = holder.getExecutorProperties().getNotify();
        if (notify != null && notify.getInterval() != null) {
            return notify.getInterval();
        }
        return DEFAULT_ALARM_INTERVAL_MINUTES;
    }
}
