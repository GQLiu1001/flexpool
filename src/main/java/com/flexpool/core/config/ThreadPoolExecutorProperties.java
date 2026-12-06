package com.flexpool.core.config;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

/**
 * 动态线程池属性配置快照。
 * <p>
 * 负责将线程池基础参数与原生 {@link java.util.concurrent.ThreadPoolExecutor}
 * 不具备的“外围运维参数”（告警阈值、通知配置）统一聚合在一起，通过 {@code threadPoolId}
 * 与运行中的线程池实例绑定。
 * <p>
 * YAML 配置结构示例：
 * <pre>{@code
 * executors:
 *   - thread-pool-id: flexpool-producer
 *     core-pool-size: 14
 *     notify:                 # 可选覆盖：对应 private NotifyConfig notify（不配为 null，回退全局配置）
 *       receives: xxx
 *       interval: 10
 *     alarm:                  # 必带默认：对应 private AlarmConfig alarm（不配默认 enable=true, 80%）
 *       enable: true
 *       queue-threshold: 80
 *       active-threshold: 80
 * }</pre>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Accessors(chain = true)
public class ThreadPoolExecutorProperties {

    /** 线程池唯一标识（核心定位键） */
    private String threadPoolId;

    /** 核心线程数 */
    private Integer corePoolSize;

    /** 最大线程数 */
    private Integer maximumPoolSize;

    /** 阻塞队列容量 */
    private Integer queueCapacity;

    /** 阻塞队列类型名称（如 LinkedBlockingQueue / ArrayBlockingQueue / ResizableCapacityLinkedBlockingQueue） */
    private String workQueue;

    /** 拒绝策略类型名称（如 AbortPolicy / CallerRunsPolicy） */
    private String rejectedHandler;

    /** 非核心线程空闲存活时间（单位：秒） */
    private Long keepAliveTime;

    /** 是否允许核心线程超时回收 */
    private Boolean allowCoreThreadTimeOut;

    /** 通知配置 */
    private NotifyConfig notify;

    /**
     * 告警配置，不同于 NotifyConfig 必须要填写配置字段，所以需要 new。
     * 注意：与 @Builder 同用时必须加 @Builder.Default，否则 builder().build() 会将默认值覆盖为 null。
     */
    @Builder.Default
    private AlarmConfig alarm = new AlarmConfig();

    /**
     * 为了和 yaml 对应，需要做内部静态类。<p>
     * 内部类设置 static 解除“必须先 new 外层”的绑定。
     */
    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class NotifyConfig {
        /** 告警接收人列表 */
        private String receives;
        /** 同一线程池告警静默间隔（分钟） */
        private Integer interval = 5;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class AlarmConfig {
        /** 是否开启告警 */
        private Boolean enable = Boolean.TRUE;
        /** 队列负载告警阈值（百分比，如 80 表示 80%） */
        private Integer queueThreshold = 80;
        /** 线程活跃度告警阈值（百分比，如 80 表示 80%） */
        private Integer activeThreshold = 80;
    }
}
