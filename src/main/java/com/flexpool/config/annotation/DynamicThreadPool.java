package com.flexpool.config.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 动态线程池标记注解，专门用来跟普通线程池做区分。
 * <p>
 * 标注在声明 {@link com.flexpool.core.executor.FlexThreadPoolExecutor} 的 {@code @Bean} 方法上，
 * 启动时会被 {@link com.flexpool.config.FlexPoolBeanPostProcessor} 自动发现、用配置覆盖参数并登记到全局注册中心。
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface DynamicThreadPool {
}
