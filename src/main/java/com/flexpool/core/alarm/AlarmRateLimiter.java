package com.flexpool.core.alarm;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 基于固定时间窗口的线程池告警频率限制器（防止告警风暴）。
 * <p>
 * 按 {@code threadPoolId + "|" + alarmType} 分组，使用 {@link ConcurrentHashMap#compute}
 * 实现原子性的“检查是否超过静默间隔 + 更新最近告警时间戳”，并发安全且时间复杂度 O(1)。
 */
public class AlarmRateLimiter {

    /** 告警时间戳缓存：key = threadPoolId + "|" + alarmType, value = 上次放行时间戳（毫秒） */
    private final Map<String, Long> alarmRecord = new ConcurrentHashMap<>();

    /** 时钟源：生产默认 System::currentTimeMillis，单测可注入可控时钟秒级验证 */
    private final LongSupplier currentTimeMillis;

    public AlarmRateLimiter() {
        this(System::currentTimeMillis);
    }

    public AlarmRateLimiter(LongSupplier currentTimeMillis) {
        this.currentTimeMillis = currentTimeMillis;
    }

    /**
     * 判断本次告警是否允许发送。
     *
     * @param threadPoolId    线程池 ID
     * @param alarmType       告警类型（ACTIVITY / CAPACITY / REJECT）
     * @param intervalMinutes 静默间隔（分钟），<= 0 表示不限流直接放行
     * @return true 允许发送；false 在时间窗口内被抑制
     */
    public boolean allowAlarm(String threadPoolId, String alarmType, int intervalMinutes) {
        if (intervalMinutes <= 0) {
            return true;
        }
        // 1. 通过 buildKey(threadPoolId, alarmType) 构造缓存键；
        String s = buildKey(threadPoolId, alarmType);
        // 2. 获取当前时间戳 long now = currentTimeMillis.getAsLong()，以及窗口毫秒数 long intervalMillis = intervalMinutes * 60_000L；
        long now = currentTimeMillis.getAsLong();
        long intervalMillis = intervalMinutes * 60_000L;
        // 3. 调用 alarmRecord.compute(key, (k, lastTime) -> { ... })：
        // map.compute(key, (k, v) -> 新值)：
        // Long v = map.get(key);           // 1. 先按 key 取出旧值 v（没有就是 null）
        // Long newValue = 你的Lambda算的值;  // 2. 根据旧值 v 算出你想存的新值
        // map.put(key, newValue);          // 3. 自动把新值写回 map
        // return newValue;                 // 4. 把写进去的新值返回给你
        // 用局部标志位显式记录是否放行，避免“同一毫秒内连续调用时旧值 v 恰好等于 now”导致 compute(...) == now 误放行 Bug
        // 由于 lambda 不能直接 flag
        // 旧代码（靠比数字猜）： 没进 if，走了 return v;（返回 1,000,000）→ 下一行拿它跟 now（也是 1,000,000）比：1,000,000 == 1,000,000 → 误判成 true！
        // 新代码（boolean[] allowed = {false} 直接记进没进 if）： 没进 if，allowed[0] 没被改过 → 稳稳返回 false！
        boolean[] allowed = {false};
        alarmRecord.compute(s, (k, v) -> {
            if (v == null || (now - v) >= intervalMillis) {
                allowed[0] = true;
                return now; // 放行：更新成当前时间
            }
            return v;       // 拦截：保持上次时间不变
        });
        return allowed[0];
    }

    private String buildKey(String threadPoolId, String alarmType) {
        return threadPoolId + "|" + alarmType;
    }
}
