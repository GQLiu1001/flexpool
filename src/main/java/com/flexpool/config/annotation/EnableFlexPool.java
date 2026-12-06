package com.flexpool.config.annotation;

import com.flexpool.config.MarkerConfiguration;
import org.springframework.context.annotation.Import;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 可插拔开关注解：标注在业务方 Spring Boot 启动类上以显式启用 FlexPool 动态线程池能力。
 * <p>
 *     如果不 @Import 的话 判断有没有需不需要就是 On 如果 @Import 到时候直接准确判断 O1 就是一个小标记。
 * <p>
 *
 * 原理：通过 @Import 向容器注册一个空标记 Bean（MarkerConfiguration.Marker），
 * FlexPoolAutoConfiguration 上标注 @ConditionalOnBean(Marker.class)，只有存在该标记才会触发自动装配。
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Import(MarkerConfiguration.class)
public @interface EnableFlexPool {
}
