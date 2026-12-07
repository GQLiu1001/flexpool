package com.flexpool.core.alarm;

import lombok.extern.slf4j.Slf4j;

/**
 * 默认告警通知实现：输出结构化 WARN 日志（零外部依赖）。
 */
@Slf4j
public class LogFlexPoolAlarmNotifier implements FlexPoolAlarmNotifier {

    @Override
    public void sendAlarm(FlexPoolAlarmMessage message) {
        log.warn("[FlexPool Alarm] type={}, poolId={}, rate={}% (threshold={}%), active={}/{}, queue={}/{}, rejectCount={}, handler={}, completed={}",
                message.getAlarmType(),
                message.getThreadPoolId(),
                message.getCurrentRate(),
                message.getThreshold(),
                message.getActivePoolSize(),
                message.getMaximumPoolSize(),
                message.getWorkQueueSize(),
                message.getWorkQueueCapacity(),
                message.getRejectCount(),
                message.getRejectedHandlerName(),
                message.getCompletedTaskCount());
    }
}
