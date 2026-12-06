package com.flexpool.core.toolkit;

import com.flexpool.core.executor.FlexThreadPoolExecutor;
import com.flexpool.core.executor.support.ResizableCapacityLinkedBlockingQueue;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 手写线程池构建器（Builder 模式）。
 * <p>
 * Builder 只要前一个方法返回了某个对象（不是 void），就能继续 . 这个返回值身上的方法。
 * <p>
 * 为什么不用 Lombok @Builder？
 * 1. 需要根据 dynamicPool 标记动态决定构建 FlexThreadPoolExecutor 还是原生 ThreadPoolExecutor；
 * 2. 需要在 build() 阶段统一执行“跨字段依赖校验”（如 corePoolSize <= maximumPoolSize、
 * allowCoreThreadTimeOut=true 时 keepAliveTime 必须 > 0）和“必填兜底校验”。
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class FlexThreadPoolBuilder {

    /**
     * 是否构建动态线程池（true -> FlexThreadPoolExecutor，false -> 原生 ThreadPoolExecutor）
     */
    private boolean dynamicPool = false;

    /**
     * 动态线程池唯一标识（dynamicPool=true 时必填）
     */
    private String threadPoolId;

    /**
     * 核心线程数（默认 CPU 核数）
     */
    private int corePoolSize = Runtime.getRuntime().availableProcessors();

    /**
     * 最大线程数（默认 CPU 核数 * 2）
     */
    private int maximumPoolSize = Runtime.getRuntime().availableProcessors() * 2;

    /**
     * 空闲线程存活时间（默认 60 秒）
     */
    private long keepAliveTime = 60L;

    /**
     * 存活时间单位（默认秒）
     */
    private TimeUnit timeUnit = TimeUnit.SECONDS;

    /**
     * 阻塞队列（未指定时默认创建指定容量的 LinkedBlockingQueue）
     */
    private BlockingQueue<Runnable> workQueue;

    /**
     * 默认队列容量（当未直接传入 workQueue 时生效）
     */
    private int queueCapacity = 1024;

    /**
     * 线程工厂（未指定时可基于 threadFactoryPrefix 自动生成带命名的 ThreadFactory）
     */
    private ThreadFactory threadFactory;

    /**
     * 线程名前缀（如 "flexpool-order-"）
     */
    private String threadFactoryPrefix;

    /**
     * 拒绝策略（默认 AbortPolicy）
     */
    private RejectedExecutionHandler rejectedHandler = new ThreadPoolExecutor.AbortPolicy();

    /**
     * 是否允许核心线程超时
     */
    private boolean allowCoreThreadTimeOut = false;

    /**
     * 优雅停机最大等待毫秒数
     */
    private long awaitTerminationMillis = 0L;

    /**
     * 外部唯一入口 静态工厂方法
     */
    public static FlexThreadPoolBuilder builder() {
        return new FlexThreadPoolBuilder();
    }

    public FlexThreadPoolBuilder dynamicPool() {
        this.dynamicPool = true;
        return this;
    }

    public FlexThreadPoolBuilder threadPoolId(String threadPoolId) {
        this.threadPoolId = threadPoolId;
        return this;
    }

    public FlexThreadPoolBuilder corePoolSize(int corePoolSize) {
        this.corePoolSize = corePoolSize;
        return this;
    }

    public FlexThreadPoolBuilder maximumPoolSize(int maximumPoolSize) {
        this.maximumPoolSize = maximumPoolSize;
        return this;
    }

    public FlexThreadPoolBuilder keepAliveTime(long keepAliveTime) {
        this.keepAliveTime = keepAliveTime;
        return this;
    }

    public FlexThreadPoolBuilder timeUnit(TimeUnit timeUnit) {
        this.timeUnit = timeUnit;
        return this;
    }

    public FlexThreadPoolBuilder workQueue(BlockingQueue<Runnable> workQueue) {
        this.workQueue = workQueue;
        return this;
    }

    public FlexThreadPoolBuilder queueCapacity(int queueCapacity) {
        this.queueCapacity = queueCapacity;
        return this;
    }

    public FlexThreadPoolBuilder threadFactory(ThreadFactory threadFactory) {
        this.threadFactory = threadFactory;
        return this;
    }

    public FlexThreadPoolBuilder threadFactory(String prefix) {
        this.threadFactoryPrefix = prefix;
        return this;
    }

    public FlexThreadPoolBuilder rejectedHandler(RejectedExecutionHandler rejectedHandler) {
        this.rejectedHandler = rejectedHandler;
        return this;
    }

    public FlexThreadPoolBuilder allowCoreThreadTimeOut(boolean allowCoreThreadTimeOut) {
        this.allowCoreThreadTimeOut = allowCoreThreadTimeOut;
        return this;
    }

    public FlexThreadPoolBuilder awaitTerminationMillis(long awaitTerminationMillis) {
        this.awaitTerminationMillis = awaitTerminationMillis;
        return this;
    }

    /**
     * 最终构建入口：在此统一完成参数合法性校验、默认值兜底与实例创建。
     */
    public ThreadPoolExecutor build() {
        // 参数校验
        //   - corePoolSize >= 0, maximumPoolSize > 0, corePoolSize <= maximumPoolSize
        //   - keepAliveTime >= 0; 若 allowCoreThreadTimeOut == true，则 keepAliveTime 必须 > 0
        //   - 若 dynamicPool == true，则 threadPoolId 不能为空或空白
        //   - queueCapacity > 0（当 workQueue 为 null 时）
        if (corePoolSize < 0 || maximumPoolSize <= 0 || corePoolSize > maximumPoolSize) {
            throw new IllegalArgumentException("Invalid corePoolSize or maximumPoolSize");
        }
        if (keepAliveTime < 0) {
            throw new IllegalArgumentException("keepAliveTime is negative");
        }
        if (allowCoreThreadTimeOut && keepAliveTime <= 0) {
            throw new IllegalArgumentException("allowCoreThreadTimeOut is negative");
        }
        if (dynamicPool && (threadPoolId == null || threadPoolId.isBlank())) {
            throw new IllegalArgumentException("threadPoolId is null");
        }
        if (workQueue == null && queueCapacity <= 0) {
            throw new IllegalArgumentException("queueCapacity must be positive");
        }
        // 2. 准备阻塞队列（动态线程池默认使用可变容量队列 ResizableCapacityLinkedBlockingQueue，普通池用原生 LinkedBlockingQueue）
        BlockingQueue<Runnable> queue = (workQueue != null)
                ? workQueue
                : (dynamicPool
                ? new ResizableCapacityLinkedBlockingQueue<>(queueCapacity)
                : new LinkedBlockingQueue<>(queueCapacity));
        // 3. 准备 threadFactory（为 null 时，用 AtomicInteger 构造一个带前缀命名的线程工厂
        // 例如优先用 threadFactoryPrefix，其次 threadPoolId，再其次 "flexpool-"）
        ThreadFactory factory = this.threadFactory;
        if (factory == null) {
            String prefix; // 优先 threadFactoryPrefix -> threadPoolId -> "flexpool-"
            if (threadFactoryPrefix != null && !threadFactoryPrefix.isBlank()) {
                prefix = threadFactoryPrefix;
            } else if (threadPoolId != null && !threadPoolId.isBlank()) {
                prefix = threadPoolId;
            } else {
                prefix = "flexpool-";
            }
            prefix = prefix.endsWith("-") ? prefix : prefix + "-";
            AtomicInteger seq = new AtomicInteger(1);
            // Java 语法规定：Lambda（和匿名内部类）里用到的外部局部变量，只能赋值一次、之后不能再改；
            // prefix 在方法栈里，build() 跑完就销毁了；
            // 而 factory 对象活在堆里。Java 底层其实是把 finalPrefix 复制了一份存进 Lambda 对象中
            // 如果允许外面继续修改原变量，就会出现“外面改了、里面还是旧值”的混乱，所以干脆直接禁止修改。
            String finalPrefix = prefix;
            factory = r -> {
                // 需要实现 ThreadFactory 里面的 newThread 方法
                Thread t = new Thread(r, finalPrefix + seq.getAndIncrement());
                t.setDaemon(false);
                return t;
            };
        }
        // 4: 准备 rejectedHandler（为 null 时兜底 new ThreadPoolExecutor.AbortPolicy()）
        RejectedExecutionHandler handler = (rejectedHandler != null)
                ? rejectedHandler
                : new ThreadPoolExecutor.AbortPolicy();
        // 5. timeunit
        TimeUnit unit = timeUnit == null ? TimeUnit.SECONDS : timeUnit;
        // 6: 根据 dynamicPool 决定创建 FlexThreadPoolExecutor 或原生 ThreadPoolExecutor
        ThreadPoolExecutor executor;
        if (dynamicPool) {
            executor = new FlexThreadPoolExecutor(
                    threadPoolId, corePoolSize, maximumPoolSize,
                    keepAliveTime, unit, queue, factory, handler, awaitTerminationMillis);
        } else {
            executor = new ThreadPoolExecutor(
                    corePoolSize, maximumPoolSize,
                    keepAliveTime, unit, queue, factory, handler);
        }
        // 7: 调用 executor.allowCoreThreadTimeOut(allowCoreThreadTimeOut) 并返回
        executor.allowCoreThreadTimeOut(allowCoreThreadTimeOut);
        return executor;
    }
}
