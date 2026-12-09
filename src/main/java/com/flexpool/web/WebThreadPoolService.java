package com.flexpool.web;

/**
 * Web 容器线程池统一管理接口。
 * <p>
 * 屏蔽 Tomcat、Jetty、Undertow 等不同 Web 容器底层线程池 API 的差异，
 * 对上层配置刷新器与控制台提供一致的“热调参 + 查状态”能力。
 */
public interface WebThreadPoolService {

    /** 动态更新 Web 容器线程池核心参数 */
    void updateThreadPool(WebThreadPoolConfig config);

    /** 采集 Web 容器线程池当前运行时状态快照 */
    WebThreadPoolState getRuntimeState();

    /** 获取当前适配的 Web 容器类型名称（如 Tomcat / Jetty） */
    String getWebContainerType();
}
