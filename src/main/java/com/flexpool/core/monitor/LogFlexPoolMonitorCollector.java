package com.flexpool.core.monitor;

import lombok.extern.slf4j.Slf4j;

/**
 * 默认监控采集器：将线程池运行时快照以结构化日志输出到本地日志（零外部依赖）。
 */
@Slf4j
public class LogFlexPoolMonitorCollector implements FlexPoolMonitorCollector {

    @Override
    public void collect(ThreadPoolRuntimeInfo info) {
        log.info("[FlexPool Monitor] poolId={}, core={}, max={}, current={}, active={}, largest={}, completed={}, queue={}({}/{}), handler={}, rejectCount={}",
                info.getThreadPoolId(),
                info.getCorePoolSize(),
                info.getMaximumPoolSize(),
                info.getCurrentPoolSize(),
                info.getActivePoolSize(),
                info.getLargestPoolSize(),
                info.getCompletedTaskCount(),
                info.getWorkQueueName(),
                info.getWorkQueueSize(),
                info.getWorkQueueCapacity(),
                info.getRejectedHandlerName(),
                info.getRejectCount());
    }
}
