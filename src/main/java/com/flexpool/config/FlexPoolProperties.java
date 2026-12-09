package com.flexpool.config;

import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.web.WebThreadPoolConfig;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Spring Boot 3 外部化配置入口（绑定 application.yaml 中 flexpool.*）。
 * <pre>{@code
 * flexpool:
 *   monitor:
 *     enable: true
 *     collect-interval: 10
 *   web:
 *     core-pool-size: 20
 *     maximum-pool-size: 200
 *     keep-alive-time: 60
 *   executors:
 *     - thread-pool-id: order-notify-pool
 *       core-pool-size: 4
 *       maximum-pool-size: 8
 *       queue-capacity: 256
 * }</pre>
 */
@Data
@ConfigurationProperties(prefix = "flexpool")
public class FlexPoolProperties {

    /** 运行时定时监控配置（默认关闭，开启后按固定周期采集并输出） */
    private MonitorConfig monitor = new MonitorConfig();

    /** Web 容器（如 Tomcat）线程池动态调参配置（可选） */
    private WebThreadPoolConfig web;

    /** 在配置文件中声明的动态线程池清单 */
    private List<ThreadPoolExecutorProperties> executors = new ArrayList<>();

    @Data
    public static class MonitorConfig {
        /** 是否开启定时监控采集（默认关闭，防止生产日志无意刷屏） */
        private Boolean enable = Boolean.FALSE;
        /** 定时采集间隔（单位：秒，默认 10 秒） */
        private Long collectInterval = 10L;
    }
}
