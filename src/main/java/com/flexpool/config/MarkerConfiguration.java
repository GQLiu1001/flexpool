package com.flexpool.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 可插拔标记配置类：由 @EnableFlexPool 通过 @Import 引入。
 */
@Configuration(proxyBeanMethods = false)
public class MarkerConfiguration {

    @Bean
    public Marker flexPoolMarker() {
        return new Marker();
    }

    /**
     * 标记类：不含任何业务逻辑，仅用于 @ConditionalOnBean 判断是否已通过 @EnableFlexPool 启用。
     */
    public static class Marker {
    }
}
