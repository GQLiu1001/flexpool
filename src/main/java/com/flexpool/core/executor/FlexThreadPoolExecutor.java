package com.flexpool.core.executor;

import lombok.Getter;

import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 自定义动态线程池基类。
 * <p>
 * 继承 JDK 原生 ThreadPoolExecutor，补齐：
 * 1. 线程池唯一标识 threadPoolId（用于注册中心定位、热更新、监控告警）
 * 2. 优雅关闭等待时长 awaitTerminationMillis（后续停机 Hook 使用）
 * 3. 预留 beforeExecute / afterExecute / terminated 扩展钩子
 */
@Getter
public class FlexThreadPoolExecutor extends ThreadPoolExecutor {

    /** 线程池唯一标识 */
    private final String threadPoolId;

    /** 优雅停机时等待存量任务完成的最大毫秒数（= 0 表示不额外等待） */
    private final long awaitTerminationMillis;

    public FlexThreadPoolExecutor(String threadPoolId,
                                  int corePoolSize,
                                  int maximumPoolSize,
                                  long keepAliveTime,
                                  TimeUnit unit,
                                  BlockingQueue<Runnable> workQueue,
                                  ThreadFactory threadFactory,
                                  RejectedExecutionHandler handler,
                                  long awaitTerminationMillis) {
        // 调用父类构造器初始化
        super(corePoolSize, maximumPoolSize, keepAliveTime, unit, workQueue, threadFactory, handler);
        if (threadPoolId == null || threadPoolId.isBlank()) {
            throw new IllegalArgumentException("threadPoolId must not be blank");
        }
        // awaitTerminationMillis = 0 停机时不额外等待
        if (awaitTerminationMillis < 0) {
            throw new IllegalArgumentException("awaitTerminationMillis must not be negative");
        }
        this.threadPoolId = threadPoolId;
        this.awaitTerminationMillis = awaitTerminationMillis;
    }

    @Override
    protected void beforeExecute(Thread t, Runnable r) {
        super.beforeExecute(t, r);
        // TODO (后续扩展): 记录任务开始时间或传递线程上下文
    }

    @Override
    protected void afterExecute(Runnable r, Throwable t) {
        super.afterExecute(r, t);
        // TODO (后续扩展): 统计任务耗时或记录未捕获异常
    }

    @Override
    protected void terminated() {
        super.terminated();
        // TODO (后续扩展): 线程池彻底终止后的资源清理或日志通知
    }
}
