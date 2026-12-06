package com.flexpool.core.executor;

import com.flexpool.core.config.ThreadPoolExecutorProperties;
import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.concurrent.ThreadPoolExecutor;

/**
 * 线程池持有者对象。
 * <p>
 * 将“运行中的线程池实例”与“对应的参数/告警配置快照”通过 threadPoolId 聚合在一起，
 * 方便注册中心统一管理，也方便后续动态刷新、监控采集和告警扫描同时读取两者。
 */
@Data
@AllArgsConstructor
public class ThreadPoolExecutorHolder {

    /** 线程池唯一标识 */
    private String threadPoolId;

    /** 实际运行的线程池实例 */
    private ThreadPoolExecutor executor;

    /** 对应的配置与告警参数 */
    private ThreadPoolExecutorProperties executorProperties;
}
