package com.flexpool.config;

import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.io.ByteArrayResource;

import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * 基于 Spring Boot 原生 Binder 的 YAML 字符串配置解析器（对应第 9 节核心工具）。
 * <p>
 * 流程：YAML 字符串 -> YamlPropertiesFactoryBean（扁平 Properties）-> MapConfigurationPropertySource -> Binder 绑定为全新的 FlexPoolProperties。
 * 这样无论是后台前端粘贴 YAML 批量刷新，还是未来接入 Nacos/Apollo，都能零侵入复用。
 */
public final class YamlConfigParser {

    private YamlConfigParser() {
    }

    public static FlexPoolProperties parse(String yamlContent) {
        if (yamlContent == null || yamlContent.isBlank()) {
            return new FlexPoolProperties();
        }
        // 1. 使用 Spring 自带的 YamlPropertiesFactoryBean 将 YAML 字符串解析为扁平键值对
        YamlPropertiesFactoryBean yamlFactory = new YamlPropertiesFactoryBean();
        yamlFactory.setResources(new ByteArrayResource(yamlContent.getBytes(StandardCharsets.UTF_8)));
        Properties properties = yamlFactory.getObject();
        if (properties == null || properties.isEmpty()) {
            return new FlexPoolProperties();
        }

        // 2. 封装成 Spring Boot 的 ConfigurationPropertySource，交给 Binder 绑定为一个全新的配置对象（不污染旧对象）
        MapConfigurationPropertySource source = new MapConfigurationPropertySource(properties);
        return new Binder(source)
                .bind("flexpool", Bindable.of(FlexPoolProperties.class))
                .orElseGet(FlexPoolProperties::new);
    }
}
