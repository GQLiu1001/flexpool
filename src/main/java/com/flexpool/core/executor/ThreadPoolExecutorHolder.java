package com.flexpool.core.executor;

import com.flexpool.core.config.ThreadPoolExecutorProperties;
import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.locks.ReentrantLock;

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

    /**
     * 当前线程池专属的热刷新互斥锁（线程 ID 级别细粒度锁）。
     * <p>
     * 为什么比 synchronized(threadPoolId.intern()) 更优雅？
     * 1. 同一个 threadPoolId 在注册表中对应唯一 Holder 实例，锁粒度同样精确到单个线程池；
     * 2. 不污染全局 JVM 字符串常量池，不会与其他库产生意外锁冲突；
     * 3. 生命周期与线程池绑定，无需额外维护锁表；且 ReentrantLock 完美兼容 JDK 21 虚拟线程。
     */
    private final ReentrantLock refreshLock = new ReentrantLock();
}
