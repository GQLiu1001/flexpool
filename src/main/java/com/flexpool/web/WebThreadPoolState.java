package com.flexpool.web;

import lombok.Builder;
import lombok.Data;

/**
 * Web 容器线程池运行时状态快照（用于监控查询与控制台展示）。
 */
@Data
@Builder
public class WebThreadPoolState {

    /** 容器类型名称（如 Tomcat / Jetty） */
    private String containerType;

    /** 核心线程数 */
    private int corePoolSize;

    /** 最大线程数 */
    private int maximumPoolSize;

    /** 当前池中线程数 */
    private int currentPoolSize;

    /** 当前活跃线程数 */
    private int activePoolSize;

    /** 历史峰值线程数 */
    private int largestPoolSize;

    /** 累计已完成任务数 */
    private long completedTaskCount;

    /** 空闲存活时间（单位：秒） */
    private long keepAliveTime;

    /** 阻塞队列实现类名称 */
    private String workQueueName;

    /** 队列当前排队任务数 */
    private int workQueueSize;

    /** 队列剩余容量 */
    private int workQueueRemainingCapacity;

    /** 队列总容量 */
    private int workQueueCapacity;

    /** 拒绝策略名称 */
    private String rejectedHandlerName;
}
