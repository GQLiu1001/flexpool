package com.flexpool.core.executor;

import com.flexpool.config.FlexPoolProperties;
import com.flexpool.config.event.FlexPoolConfigUpdateEvent;
import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.core.enums.RejectedPolicyTypeEnum;
import com.flexpool.core.executor.support.ResizableCapacityLinkedBlockingQueue;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 动态线程池并发安全热刷新引擎。
 * <p>
 * 与具体配置来源（后台控制页面 / YAML 上传 / Nacos / Redis 广播）彻底解耦，
 * 任何入口拿到新的 ThreadPoolExecutorProperties 后，统一调用本类完成：
 * 1. 按线程池级互斥锁加锁（holder.getRefreshLock()）；
 * 2. 新旧参数 Diff 对比（无变化直接幂等跳过）；
 * 3. 安全顺序热更新运行中线程池参数；
 * 4. 合并更新元数据快照并打印 “旧值 -> 新值” 审计日志。
 */
@Slf4j
public class FlexPoolRefresher {

    /**
     * 监听 Spring 容器中发布的配置变更事件，触发批量热刷新。
     */
    @EventListener
    public void onConfigUpdate(FlexPoolConfigUpdateEvent event) {
        // 从 event 取出 FlexPoolProperties，若非空则调用 refreshAll(props.getExecutors())
        FlexPoolProperties flexPoolProperties = event.getFlexPoolProperties();
        if (Objects.isNull(flexPoolProperties)) {
            // Spring 事件默认同步广播，一个监听器抛异常会打断后面其他监听器的执行
            return;
        }
        refreshAll(flexPoolProperties.getExecutors());
    }

    /**
     * 批量刷新多个线程池配置，返回实际发生变更的线程池数量。
     */
    public int refreshAll(List<ThreadPoolExecutorProperties> propertiesList) {
        if (propertiesList == null || propertiesList.isEmpty()) {
            return 0;
        }
        int updatedCount = 0;
        for (ThreadPoolExecutorProperties props : propertiesList) {
            if (refresh(props)) {
                updatedCount++;
            }
        }
        return updatedCount;
    }

    /**
     * 并发安全地热刷新单个线程池参数。
     *
     * @param updated 新的配置参数（允许只传部分需要修改的字段，null 字段保持原值不变）
     * @return true 表示检测到差异并成功刷新；false 表示未找到线程池或参数无变化
     */
    public boolean refresh(ThreadPoolExecutorProperties updated) {
        if (updated == null || updated.getThreadPoolId() == null || updated.getThreadPoolId().isBlank()) {
            return false;
        }
        String threadPoolId = updated.getThreadPoolId();
        ThreadPoolExecutorHolder holder = FlexPoolRegistry.getHolder(threadPoolId);
        if (holder == null) {
            log.warn("No thread pool found in registry for id: {}", threadPoolId);
            return false;
        }
        // 1: 从 holder 获取专属锁 ReentrantLock，确保同一线程池的并发刷新串行原子执行
        ReentrantLock refreshLock = holder.getRefreshLock();
        refreshLock.lock();
        try {
            // 2: 在锁内读取当前快照 current 与运行中线程池 executor
            ThreadPoolExecutorProperties current = holder.getExecutorProperties();
            ThreadPoolExecutor executor = holder.getExecutor();
            // 3: 无实质性变化直接幂等跳过
            if (!hasDifference(current, updated, executor)) {
                return false;
            }
            // 4: 将差异参数安全应用到运行中线程池
            applyChanges(current, updated, executor);
            // 5: 合并非空字段生成最新快照并写回 Holder
            ThreadPoolExecutorProperties merged = mergeProperties(current, updated);
            holder.setExecutorProperties(merged);
            // 6: 打印 “旧值 -> 新值” 审计日志
            log.info("Refreshed thread pool [{}]: core {}->{}, max {}->{}, queueCapacity {}->{}, keepAlive {}->{}, allowCoreTimeout {}->{}, rejected {}->{}",
                    threadPoolId,
                    current.getCorePoolSize(), merged.getCorePoolSize(),
                    current.getMaximumPoolSize(), merged.getMaximumPoolSize(),
                    current.getQueueCapacity(), merged.getQueueCapacity(),
                    current.getKeepAliveTime(), merged.getKeepAliveTime(),
                    current.getAllowCoreThreadTimeOut(), merged.getAllowCoreThreadTimeOut(),
                    current.getRejectedHandler(), merged.getRejectedHandler());
            return true;
        } finally {
            refreshLock.unlock();
        }
    }

    /**
     * 对比新旧配置是否存在实质性差异（忽略 updated 中为 null 的字段）。
     */
    private boolean hasDifference(ThreadPoolExecutorProperties current,
                                  ThreadPoolExecutorProperties updated,
                                  ThreadPoolExecutor executor) {
        return isChanged(current.getCorePoolSize(), updated.getCorePoolSize())
                || isChanged(current.getMaximumPoolSize(), updated.getMaximumPoolSize())
                || isChanged(current.getKeepAliveTime(), updated.getKeepAliveTime())
                || isChanged(current.getAllowCoreThreadTimeOut(), updated.getAllowCoreThreadTimeOut())
                || isChanged(current.getRejectedHandler(), updated.getRejectedHandler())
                || isQueueCapacityChanged(current, updated, executor);
    }

    private boolean isQueueCapacityChanged(ThreadPoolExecutorProperties current,
                                           ThreadPoolExecutorProperties updated,
                                           ThreadPoolExecutor executor) {
        Integer newCapacity = updated.getQueueCapacity();
        BlockingQueue<Runnable> queue = executor.getQueue();
        return newCapacity != null
                && !Objects.equals(current.getQueueCapacity(), newCapacity)
                && queue instanceof ResizableCapacityLinkedBlockingQueue<?>;
    }

    private <T> boolean isChanged(T before, T after) {
        return after != null && !Objects.equals(before, after);
    }

    /**
     * 将新参数安全应用到运行中的 ThreadPoolExecutor。
     */
    private void applyChanges(ThreadPoolExecutorProperties current,
                              ThreadPoolExecutorProperties updated,
                              ThreadPoolExecutor executor) {
        // 1. 先算目标 core / max（未传则保留线程池当前值）并做合法性校验
        // 扩容（2/4 → 8/16）：先改 core=8 会出现中间态 8/4 炸掉 → 必须 先 max=16，再 core=8；
        // 缩容（8/16 → 2/4）：先改 max=4 会出现中间态 8/4 炸掉 → 必须 先 core=2，再 max=4。
        int targetCore = updated.getCorePoolSize() != null ? updated.getCorePoolSize() : executor.getCorePoolSize();
        int targetMax = updated.getMaximumPoolSize() != null ? updated.getMaximumPoolSize() : executor.getMaximumPoolSize();
        if (targetCore < 0 || targetMax <= 0 || targetCore > targetMax) {
            throw new IllegalArgumentException(
                    "Invalid corePoolSize/maximumPoolSize: core=" + targetCore + ", max=" + targetMax);
        }
        // JDK 17+ 要求任意时刻 corePoolSize <= maximumPoolSize：新核心大于旧最大时，必须先扩 max 再改 core
        if (targetCore > executor.getMaximumPoolSize()) {
            executor.setMaximumPoolSize(targetMax);
            executor.setCorePoolSize(targetCore);
        } else {
            executor.setCorePoolSize(targetCore);
            executor.setMaximumPoolSize(targetMax);
        }

        // 2. 空闲存活时间
        if (isChanged(current.getKeepAliveTime(), updated.getKeepAliveTime())) {
            executor.setKeepAliveTime(updated.getKeepAliveTime(), TimeUnit.SECONDS);
        }

        // 3. 是否允许核心线程超时
        if (isChanged(current.getAllowCoreThreadTimeOut(), updated.getAllowCoreThreadTimeOut())) {
            executor.allowCoreThreadTimeOut(updated.getAllowCoreThreadTimeOut());
        }

        // 4. 拒绝策略
        if (isChanged(current.getRejectedHandler(), updated.getRejectedHandler())) {
            executor.setRejectedExecutionHandler(RejectedPolicyTypeEnum.createPolicy(updated.getRejectedHandler()));
        }

        // 5. 队列容量热更新（仅当底层队列是 ResizableCapacityLinkedBlockingQueue 时生效）
        if (isQueueCapacityChanged(current, updated, executor)) {
            ResizableCapacityLinkedBlockingQueue<?> resizableQueue =
                    (ResizableCapacityLinkedBlockingQueue<?>) executor.getQueue();
            resizableQueue.setCapacity(updated.getQueueCapacity());
        }
    }

    /**
     * 合并新旧配置生成新快照：updated 中为 null 的字段保留 current 原值，避免部分更新冲掉已有元数据。
     */
    private ThreadPoolExecutorProperties mergeProperties(ThreadPoolExecutorProperties current,
                                                         ThreadPoolExecutorProperties updated) {
        return ThreadPoolExecutorProperties.builder()
                .threadPoolId(current.getThreadPoolId())
                .corePoolSize(updated.getCorePoolSize() != null ? updated.getCorePoolSize() : current.getCorePoolSize())
                .maximumPoolSize(updated.getMaximumPoolSize() != null ? updated.getMaximumPoolSize() : current.getMaximumPoolSize())
                .queueCapacity(updated.getQueueCapacity() != null ? updated.getQueueCapacity() : current.getQueueCapacity())
                .workQueue(updated.getWorkQueue() != null ? updated.getWorkQueue() : current.getWorkQueue())
                .rejectedHandler(updated.getRejectedHandler() != null ? updated.getRejectedHandler() : current.getRejectedHandler())
                .keepAliveTime(updated.getKeepAliveTime() != null ? updated.getKeepAliveTime() : current.getKeepAliveTime())
                .allowCoreThreadTimeOut(updated.getAllowCoreThreadTimeOut() != null
                        ? updated.getAllowCoreThreadTimeOut()
                        : current.getAllowCoreThreadTimeOut())
                .notify(updated.getNotify() != null ? updated.getNotify() : current.getNotify())
                .alarm(updated.getAlarm() != null ? updated.getAlarm() : current.getAlarm())
                .build();
    }
}
