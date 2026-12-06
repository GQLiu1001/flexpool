package com.flexpool.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * FlexPool Spring Boot 3 自动装配入口。
 * <p>
 * 1. 通过 META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports 注册；
 * 2. 标注 @AutoConfiguration（Boot 3 规范，默认 proxyBeanMethods = false）；
 * 3. 通过 @ConditionalOnProperty 支持 flexpool.enabled=false 一键关闭整个组件。
 */
// 标明这个类是 Starter 专用的自动配置类（跟 AutoConfiguration.imports 里的声明配对使用）。
@AutoConfiguration
// 把 FlexPoolProperties 注册成一个 Spring Bean，并自动把 YAML 里 flexpool.* 的值塞进去
// 扫描 Starter 包路径 com.flexpool 下的类
@EnableConfigurationProperties(FlexPoolProperties.class)
// prefix = "flexpool" + name = "enabled"：合起来定位配置键 flexpool.enabled；
// havingValue = "true"：配置值必须等于 "true" 才生效；
// matchIfMissing = true：如果用户 YAML 里压根没写这一行，也算匹配成功（默认开启）。
@ConditionalOnProperty(prefix = "flexpool", name = "enabled", havingValue = "true", matchIfMissing = true)
public class FlexPoolAutoConfiguration {

    // 后续第 8 节开始，我们会在这里逐个注册：
    // - 动态线程池 Bean 后置处理器（BeanPostProcessor）
    // - 配置热刷新监听器
    // - 优雅停机监听器（ContextClosedEvent）
}
