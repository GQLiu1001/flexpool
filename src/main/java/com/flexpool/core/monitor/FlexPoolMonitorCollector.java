package com.flexpool.core.monitor;

/**
 * 线程池监控指标采集扩展点（策略模式 + 函数式接口）。
 * <p>
 * 默认实现为 {@link LogFlexPoolMonitorCollector}（输出结构化 INFO 日志）；
 * 后续可零侵入扩展 Micrometer、Prometheus、时序数据库或前端 WebSocket 推送。
 */
@FunctionalInterface
public interface FlexPoolMonitorCollector {

    void collect(ThreadPoolRuntimeInfo runtimeInfo);
}
