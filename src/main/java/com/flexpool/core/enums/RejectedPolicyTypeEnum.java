package com.flexpool.core.enums;

import lombok.AllArgsConstructor;
import lombok.Getter;

import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.Supplier;

/**
 * 拒绝策略类型枚举：把 YAML 配置文件里的策略名称字符串，映射成 JDK 对应的拒绝策略对象。
 */
@Getter
@AllArgsConstructor
public enum RejectedPolicyTypeEnum {

    ABORT_POLICY("AbortPolicy", ThreadPoolExecutor.AbortPolicy::new),
    CALLER_RUNS_POLICY("CallerRunsPolicy", ThreadPoolExecutor.CallerRunsPolicy::new),
    DISCARD_OLDEST_POLICY("DiscardOldestPolicy", ThreadPoolExecutor.DiscardOldestPolicy::new),
    DISCARD_POLICY("DiscardPolicy", ThreadPoolExecutor.DiscardPolicy::new);

    private final String name;
    // Consumer<T>（消费者）：只进不出 — 传进去一个 t，干完活返回 void（accept(T t)）。
    // Supplier<T>（供应者 / 工厂）：只出不进 — 不传参数，每次调 get() 就吐出一个对象（T get()）。
    private final Supplier<RejectedExecutionHandler> supplier;

    /**
     * 根据名称（忽略大小写）创建对应的拒绝策略实例。
     *
     * @param name 策略名称（如 "CallerRunsPolicy"）
     * @return 拒绝策略实例；若未匹配则抛出 IllegalArgumentException
     */
    public static RejectedExecutionHandler createPolicy(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Rejected policy name must not be blank");
        }
        // Java 编译器会在枚举类里 创建 RejectedPolicyTypeEnum[] values()：返回所有枚举项组成的数组；
        //   RejectedPolicyTypeEnum valueOf(String name)：按枚举常量名（如 "ABORT_POLICY"）查单个枚举项。
        //
        // 遍历 values()，忽略大小写匹配 each.getName().equalsIgnoreCase(name)，
        // 命中则调用 each.getSupplier().get() 返回；未命中则抛 IllegalArgumentException
        for (RejectedPolicyTypeEnum each : values()) {
            if (each.getName().equalsIgnoreCase(name.trim())) {
                // 枚举工厂模式
                return each.getSupplier().get();
            }
        }
        throw new IllegalArgumentException("Unsupported rejected policy: " + name);
    }
}
