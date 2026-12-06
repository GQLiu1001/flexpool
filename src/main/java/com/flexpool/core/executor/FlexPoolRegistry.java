package com.flexpool.core.executor;

import com.flexpool.core.config.ThreadPoolExecutorProperties;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 全局动态线程池注册中心。
 * <p>
 * 负责收敛并统一管理应用内所有动态线程池实例，杜绝业务代码随处 new 线程池导致的资源失控。
 */
// @NoArgsConstructor 会把私有构造改成 public
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class FlexPoolRegistry {

    /** key = threadPoolId, value = 线程池与配置的聚合 Holder */
    private static final Map<String, ThreadPoolExecutorHolder> HOLDER_MAP = new ConcurrentHashMap<>();

    /**
     * 注册一个线程池及其配置到全局管理器。
     */
    public static void putHolder(String threadPoolId,
                                 ThreadPoolExecutor executor,
                                 ThreadPoolExecutorProperties properties) {
        // 校验 threadPoolId、executor 不为空
        if (threadPoolId == null || threadPoolId.isBlank()) {
            throw new IllegalArgumentException("threadPoolId is null");
        }
        Objects.requireNonNull(executor, "executor must not be null");
        // 构造 ThreadPoolExecutorHolder 并放入 HOLDER_MAP
        ThreadPoolExecutorHolder threadPoolExecutorHolder = new ThreadPoolExecutorHolder(threadPoolId, executor, properties);
        HOLDER_MAP.put(threadPoolId, threadPoolExecutorHolder);
    }

    /**
     * 按唯一标识获取线程池 Holder。
     */
    public static ThreadPoolExecutorHolder getHolder(String threadPoolId) {
        if (threadPoolId == null ||threadPoolId.isBlank()) {
            throw new IllegalArgumentException("threadPoolId is null");
        }
        // 从 HOLDER_MAP 中查询并返回
        return HOLDER_MAP.get(threadPoolId);
    }

    /**
     * 获取当前已注册的全部线程池 Holder（供监控采集、告警扫描、优雅停机遍历使用）。
     */
    public static Collection<ThreadPoolExecutorHolder> getAllHolders() {
        // 返回不可变视图或 HOLDER_MAP.values()
        return HOLDER_MAP.values();
    }

    /**
     * 按 ID 移除注册项（便于动态销毁或单元测试清理）。
     */
    public static void removeHolder(String threadPoolId) {
        // 从 HOLDER_MAP 中移除
        if (threadPoolId == null ||threadPoolId.isBlank()) {
            throw new IllegalArgumentException("threadPoolId is null");
        }
        HOLDER_MAP.remove(threadPoolId);
    }

    /**
     * 清空注册表（仅建议用于单元测试 @AfterEach 隔离状态）。
     */
    public static void clear() {
        HOLDER_MAP.clear();
    }
}
