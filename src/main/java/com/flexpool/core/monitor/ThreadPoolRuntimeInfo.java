package com.flexpool.core.monitor;

import com.flexpool.core.executor.FlexThreadPoolExecutor;
import com.flexpool.core.executor.ThreadPoolExecutorHolder;
import lombok.Builder;
import lombok.Data;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 动态线程池运行时指标快照模型。
 * <p>
 * 统一承载所有监控维度（日志监控、Micrometer、本地控制台 API 均可直接复用此快照）。
 */
@Data
@Builder
public class ThreadPoolRuntimeInfo {

    /** 线程池唯一标识 */
    private String threadPoolId;

    /** 核心线程数（无锁读取） */
    private int corePoolSize;

    /** 最大线程数（无锁读取） */
    private int maximumPoolSize;

    /** 当前池中线程数（内部竞争 mainLock，避免高频调用） */
    private int currentPoolSize;

    /** 当前活跃线程数（内部竞争 mainLock，避免高频调用） */
    private int activePoolSize;

    /** 历史峰值线程数（内部竞争 mainLock，避免高频调用） */
    private int largestPoolSize;

    /** 累计已完成任务数（内部竞争 mainLock，避免高频调用） */
    private long completedTaskCount;

    /** 阻塞队列实现类名称 */
    private String workQueueName;

    /** 队列总容量（size + remainingCapacity） */
    private int workQueueCapacity;

    /** 队列当前排队任务数 */
    private int workQueueSize;

    /** 队列剩余可用容量 */
    private int workQueueRemainingCapacity;

    /** 拒绝策略名称 */
    private String rejectedHandlerName;

    /** 累计拒绝次数（非 FlexThreadPoolExecutor 时为 -1L） */
    private long rejectCount;

    /**
     * 从注册中心的 {@link ThreadPoolExecutorHolder} 采集一份完整的运行时指标快照。<p>
     *     from(单个对象)：专门用来表示“从另一个对象转换/提取出当前对象”，读起来就像英文短语一样自然
     */
    public static ThreadPoolRuntimeInfo from(ThreadPoolExecutorHolder holder) {
        // 1. 取出运行中的线程池实例与底层阻塞队列
        ThreadPoolExecutor executor = holder.getExecutor();
        BlockingQueue<Runnable> queue = executor.getQueue();

        // 2. 采集队列当前排队数、剩余容量，以及累计拒绝次数（非 FlexThreadPoolExecutor 时用 -1L 标记不支持）
        int queueSize = queue.size();
        int remainingCapacity = queue.remainingCapacity();
        long rejectCount = (executor instanceof FlexThreadPoolExecutor flexPoolExecutor)
                ? flexPoolExecutor.getRejectCount().get()
                : -1L;

        // 3. 组装完整运行时快照（注意：getPoolSize / getActiveCount / getLargestPoolSize / getCompletedTaskCount 会竞争 mainLock）
        return ThreadPoolRuntimeInfo.builder()
                .threadPoolId(holder.getThreadPoolId())
                .corePoolSize(executor.getCorePoolSize())
                .maximumPoolSize(executor.getMaximumPoolSize())
                .currentPoolSize(executor.getPoolSize())
                .activePoolSize(executor.getActiveCount())
                .largestPoolSize(executor.getLargestPoolSize())
                .completedTaskCount(executor.getCompletedTaskCount())
                .workQueueName(queue.getClass().getSimpleName())
                .workQueueSize(queueSize)
                .workQueueRemainingCapacity(remainingCapacity)
                .workQueueCapacity(queueSize + remainingCapacity)
                // 通过包装器重写的 toString() 拿到真实策略类名（而非匿名类空名）
                .rejectedHandlerName(executor.getRejectedExecutionHandler().toString())
                .rejectCount(rejectCount)
                .build();
    }

    /**
     * 原地将最新快照数据同步到当前对象（不替换对象引用）。
     * <p>
     * 供 Micrometer Gauge 缓存对象原地刷新使用，避免频繁更换对象导致 Gauge 弱引用失效返回 NaN。
     */
    public void updateFrom(ThreadPoolRuntimeInfo latest) {
        this.corePoolSize = latest.corePoolSize;
        this.maximumPoolSize = latest.maximumPoolSize;
        this.currentPoolSize = latest.currentPoolSize;
        this.activePoolSize = latest.activePoolSize;
        this.largestPoolSize = latest.largestPoolSize;
        this.completedTaskCount = latest.completedTaskCount;
        this.workQueueName = latest.workQueueName;
        this.workQueueCapacity = latest.workQueueCapacity;
        this.workQueueSize = latest.workQueueSize;
        this.workQueueRemainingCapacity = latest.workQueueRemainingCapacity;
        this.rejectedHandlerName = latest.rejectedHandlerName;
        this.rejectCount = latest.rejectCount;
    }
}
