package com.flexpool.core.executor;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;

import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 自定义动态线程池基类。
 * <p>
 * 继承 JDK 原生 ThreadPoolExecutor，补齐：
 * 1. 线程池唯一标识 threadPoolId（用于注册中心定位、热更新、监控告警）
 * 2. 拒绝策略轻量级静态包装计数 rejectCount（拦截所有构造与热更新设置的拒绝策略，零反射）
 * 3. 重写 shutdown() 实现两阶段优雅停机（配合 Spring @Bean 默认自动销毁推断，停机时自动等待存量任务跑完）
 * 4. 预留 beforeExecute / afterExecute / terminated 扩展钩子
 */
@Slf4j
@Getter
public class FlexThreadPoolExecutor extends ThreadPoolExecutor {

    /** 线程池唯一标识 */
    private final String threadPoolId;

    /** 线程池拒绝策略累计触发次数 */
    private final AtomicLong rejectCount = new AtomicLong();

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
        // 通过重写后的 setRejectedExecutionHandler 为初始拒绝策略套上计数包装
        setRejectedExecutionHandler(handler);
    }

    /**
     * 重写设置拒绝策略方法：无论是初始构造还是运行期热刷新切换拒绝策略，
     * 都用轻量级匿名内部类（静态代理）包装一层，零反射完成拒绝计数，并重写 toString() 保留真实策略类名。
     */
    @Override
    public void setRejectedExecutionHandler(RejectedExecutionHandler handler) {
        Objects.requireNonNull(handler, "handler must not be null");
        RejectedExecutionHandler wrapper = new RejectedExecutionHandler() {
            @Override
            public void rejectedExecution(Runnable r, ThreadPoolExecutor executor) {
                rejectCount.incrementAndGet();
                handler.rejectedExecution(r, executor);
            }

            @Override
            public String toString() {
                return handler.getClass().getSimpleName();
            }
        };
        super.setRejectedExecutionHandler(wrapper);
    }

    /**
     * 重写优雅停机方法：Spring 容器销毁 @Bean 时会自动推断并调用无参 shutdown()，无需业务方手动加 @PreDestroy。
     * <p>
     * 两阶段关闭流程：
     * 1. 防重复关闭检查（isShutdown）；
     * 2. 调用父类 super.shutdown() 立即停止接收新任务，同时放行队列与在途存量任务继续执行；
     * 3. 若配置了 awaitTerminationMillis > 0，最多阻塞等待指定时长（任务提前跑完会立即返回，不会死等）；
     * 4. 若等待期间当前停机线程被中断，必须恢复线程中断标志位（Thread.currentThread().interrupt()）。
     */
    @Override
    public void shutdown() {
        // 1. 防重复关闭：Spring 销毁回调或业务方手动调用多次时保持幂等
        if (isShutdown()) {
            return;
        }
        // 2. 停止接收新任务，已提交到队列和正在执行的存量任务会继续执行
        super.shutdown();
        // 3. 未配置等待时长（<= 0）时走快速关闭模式，直接返回
        if (this.awaitTerminationMillis <= 0) {
            return;
        }
        log.info("Before shutting down ExecutorService [{}], max wait {} ms", threadPoolId, awaitTerminationMillis);
        try {
            // 4. 阻塞等待存量任务完成，最多等待 awaitTerminationMillis 毫秒（提前完成会立刻返回）
            boolean terminated = this.awaitTermination(this.awaitTerminationMillis, TimeUnit.MILLISECONDS);
            if (!terminated) {
                log.warn("Timed out after {} ms while waiting for ExecutorService [{}] to terminate",
                        awaitTerminationMillis, threadPoolId);
            } else {
                log.info("ExecutorService [{}] has been gracefully shutdown", threadPoolId);
            }
        } catch (InterruptedException ex) {
            log.warn("Interrupted while waiting for ExecutorService [{}] to terminate", threadPoolId);
            // 5. 关键并发规范：捕获 InterruptedException 后必须恢复中断状态，让上层调用方感知到中断信号
            Thread.currentThread().interrupt();
        }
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
