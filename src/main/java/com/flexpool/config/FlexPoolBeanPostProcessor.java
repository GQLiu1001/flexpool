package com.flexpool.config;

import com.flexpool.config.annotation.DynamicThreadPool;
import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.core.enums.RejectedPolicyTypeEnum;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.FlexThreadPoolExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 动态线程池 Bean 后置处理器（启动期接管核心）。
 * <p>
 * 在每个 Spring Bean 初始化完成后执行：
 * 1. 识别类型为 FlexThreadPoolExecutor 且标有 @DynamicThreadPool 注解的 Bean；
 * 2. 根据 threadPoolId 从 FlexPoolProperties 中查找外部配置，覆盖本地写死的初始参数；
 * 3. 注册进全局注册中心 FlexPoolRegistry，供后续运行时热刷新、监控告警与优雅停机使用。
 */
@Slf4j
@RequiredArgsConstructor
public class FlexPoolBeanPostProcessor implements BeanPostProcessor, ApplicationContextAware {

    private final FlexPoolProperties properties;

    private ApplicationContext applicationContext;

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) throws BeansException {
        this.applicationContext = applicationContext;
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
        // springboot 会维护 List<BeanPostProcessor> 列表
        // 统一把每个造好的 Bean 递给所有安检员，由安检员自己写第一行 if 决定“归不归我管”，不归自己管就零成本 return bean 放行。
        //
        // 1. 不是 FlexThreadPoolExecutor，直接放行
        //  判断完类型后直接顺手帮你强转成变量 executor
        if (!(bean instanceof FlexThreadPoolExecutor executor)) {
            return bean;
        }
        // 2: 调用 applicationContext.findAnnotationOnBean(beanName, DynamicThreadPool.class)
        //         检查该 Bean 是否标了 @DynamicThreadPool（注意：不能用 bean.getClass().getAnnotation，
        //         因为注解标在 @Bean 工厂方法上！如果没标注解，直接 return bean;）
        // 问 Spring 大管家：这个 Bean 上有没有贴 @DynamicThreadPool 贴纸？没贴就放行
        DynamicThreadPool annotation = applicationContext.findAnnotationOnBean(beanName, DynamicThreadPool.class);
        if (annotation == null) {
            return bean;
        }
        // 3: 强转为 FlexThreadPoolExecutor，拿着它的 threadPoolId 去 properties.getExecutors() 里查找同名配置：
        //         - 找不到则抛 IllegalStateException("The thread pool id does not exist in configuration: " + threadPoolId)
        // 去 YAML 配置列表里，按 threadPoolId 找对应的外部配置
        String threadPoolId = executor.getThreadPoolId();
        ThreadPoolExecutorProperties executorProperties = properties.getExecutors().stream()
                .filter(each -> Objects.equals(threadPoolId, each.getThreadPoolId()))
                // 其实就是循环找到之后 break
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "The thread pool id does not exist in configuration: " + threadPoolId));
        // 4: 调用 overrideLocalThreadPoolConfig(executorProperties, executor) 用配置覆盖本地参数
        // 用外部配置覆盖本地写死的初始参数
        overrideLocalThreadPoolConfig(executorProperties, executor);
        // 5: 调用 FlexPoolRegistry.putHolder(executor.getThreadPoolId(), executor, executorProperties) 完成注册
        // 登记到全局注册中心，方便后面热更新/监控
        FlexPoolRegistry.putHolder(threadPoolId, executor, executorProperties);
        return bean;
    }

    /**
     * 使用外部配置覆盖本地硬编码的线程池参数（仅覆盖配置中非空的字段）。
     */
    private void overrideLocalThreadPoolConfig(ThreadPoolExecutorProperties props,
                                               FlexThreadPoolExecutor executor) {
        // 1: 覆盖 corePoolSize 和 maximumPoolSize（经典面试顺序坑！）
        //   - 算出目标 newCore（props.getCorePoolSize() != null ? ... : executor.getCorePoolSize()）
        //     和目标 newMax（props.getMaximumPoolSize() != null ? ... : executor.getMaximumPoolSize()）
        int newCore = props.getCorePoolSize() != null ? props.getCorePoolSize() : executor.getCorePoolSize();
        int newMax = props.getMaximumPoolSize() != null ? props.getMaximumPoolSize() : executor.getMaximumPoolSize();
        //   - 校验 newCore <= newMax
        if (newCore > newMax) {
            throw new IllegalArgumentException("corePoolSize must not exceed maximumPoolSize");
        }
        //   - 关键顺序：
        //       if (newCore > executor.getMaximumPoolSize()) -> 先 setMaximumPoolSize(newMax)，再 setCorePoolSize(newCore)
        //       else -> 先 setCorePoolSize(newCore)，再 setMaximumPoolSize(newMax)
        //       如果新核心 > 旧最大，必须先扩最大再扩核心，否则 JDK 会报错/不生效！
        if (newCore > executor.getMaximumPoolSize()) {
            executor.setMaximumPoolSize(newMax);
            executor.setCorePoolSize(newCore);
        } else {
            executor.setCorePoolSize(newCore);
            executor.setMaximumPoolSize(newMax);
        }
        // 2: 若 props.getKeepAliveTime() != null，调用 executor.setKeepAliveTime(..., TimeUnit.SECONDS)
        if (props.getKeepAliveTime() != null) {
            executor.setKeepAliveTime(props.getKeepAliveTime(), TimeUnit.SECONDS);
        }
        // 3: 若 props.getAllowCoreThreadTimeOut() != null，调用 executor.allowCoreThreadTimeOut(...)
        if (props.getAllowCoreThreadTimeOut() != null) {
            executor.allowCoreThreadTimeOut(props.getAllowCoreThreadTimeOut());
        }
        // 4: 若 props.getRejectedHandler() != null && !isBlank()，
        // 通过 RejectedPolicyTypeEnum.createPolicy(...) 构造策略并调用 executor.setRejectedExecutionHandler(...)
        if (props.getRejectedHandler() != null && !props.getRejectedHandler().isBlank()) {
            executor.setRejectedExecutionHandler(RejectedPolicyTypeEnum.createPolicy(props.getRejectedHandler()));
        }
    }
}
