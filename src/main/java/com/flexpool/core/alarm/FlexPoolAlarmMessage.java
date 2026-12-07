package com.flexpool.core.alarm;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 线程池阈值告警消息快照。
 */
@Data
@Builder
public class FlexPoolAlarmMessage {

    /** 告警类型：ACTIVITY（线程活跃度）/ CAPACITY（队列负载）/ REJECT（拒绝策略） */
    private String alarmType;

    /** 线程池唯一标识 */
    private String threadPoolId;

    /** 核心线程数 */
    private int corePoolSize;

    /** 最大线程数 */
    private int maximumPoolSize;

    /** 当前活跃线程数 */
    private int activePoolSize;

    /** 当前池中线程数 */
    private int currentPoolSize;

    /** 已完成任务数 */
    private long completedTaskCount;

    /** 历史峰值线程数 */
    private int largestPoolSize;

    /** 阻塞队列实现类名称 */
    private String workQueueName;

    /** 当前队列排队任务数 */
    private int workQueueSize;

    /** 队列剩余容量 */
    private int workQueueRemainingCapacity;

    /** 队列总容量 */
    private int workQueueCapacity;

    /** 拒绝策略名称 */
    private String rejectedHandlerName;

    /** 累计拒绝任务次数（非 FlexThreadPoolExecutor 时为 -1） */
    private long rejectCount;

    /** 触发本次告警的实际比率（百分比，如 80 表示 80%） */
    private int currentRate;

    /** 配置的告警阈值（百分比，如 80 表示 80%） */
    private int threshold;

    /** 告警触发时间 */
    private LocalDateTime timestamp;
}
