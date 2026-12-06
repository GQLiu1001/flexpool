package com.flexpool.config;

import com.flexpool.core.config.ThreadPoolExecutorProperties;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * Spring Boot 3 外部化配置入口（绑定 application.yaml 中 flexpool.*）。
 * <pre>{@code
 * flexpool:
 *   enabled: true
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

    /** 是否启用动态线程池自动装配（默认开启） */
    // 给这个 字段 一个类型。
    private boolean enabled = true;

    /** 在配置文件中声明的动态线程池清单 */
    private List<ThreadPoolExecutorProperties> executors = new ArrayList<>();
}
