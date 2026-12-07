package com.flexpool.core.alarm;

/**
 * 线程池告警通知扩展点（函数式接口）。
 * <p>
 * 默认实现为 {@link LogFlexPoolAlarmNotifier}（输出 WARN 日志）；
 * 业务方只需在 Spring 容器中自定义一个 {@code @Bean FlexPoolAlarmNotifier}，
 * 即可通过 {@code @ConditionalOnMissingBean} 无缝替换为钉钉、飞书、邮件或 WebSocket 推送。
 */
@FunctionalInterface
public interface FlexPoolAlarmNotifier {

    void sendAlarm(FlexPoolAlarmMessage message);
}
