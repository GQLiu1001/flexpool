package com.flexpool.web;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Web 容器（Tomcat / Jetty / Undertow）线程池动态调参配置。
 * <p>
 * 允许只传部分需要调整的字段（为 null 的字段保持当前运行值不变）。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class WebThreadPoolConfig {

    /** 核心线程数（对应 Tomcat minSpareThreads / Jetty minThreads） */
    private Integer corePoolSize;

    /** 最大线程数（对应 Tomcat maxThreads / Jetty maxThreads） */
    private Integer maximumPoolSize;

    /** 非核心线程空闲存活时间（单位：秒） */
    private Long keepAliveTime;
}
