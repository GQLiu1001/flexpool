package com.flexpool.config;

import com.flexpool.core.alarm.FlexPoolAlarmChecker;
import com.flexpool.core.alarm.FlexPoolAlarmNotifier;
import com.flexpool.core.alarm.LogFlexPoolAlarmNotifier;
import com.flexpool.core.executor.FlexPoolRefresher;
import com.flexpool.core.monitor.FlexPoolMonitor;
import com.flexpool.core.monitor.FlexPoolMonitorCollector;
import com.flexpool.core.monitor.LogFlexPoolMonitorCollector;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import java.util.List;

/**
 * FlexPool Spring Boot 3 自动装配入口。
 * <p>
 * 1. 通过 META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports 注册；
 * 2. 标注 @AutoConfiguration（Boot 3 规范，默认 proxyBeanMethods = false）；
 * 3. 通过 @ConditionalOnBean(MarkerConfiguration.Marker.class) 与 @EnableFlexPool 配合实现按需加载。
 */
// 标明这个类是 Starter 专用的自动配置类（跟 AutoConfiguration.imports 里的声明配对使用）。
@AutoConfiguration
// 把 FlexPoolProperties 注册成一个 Spring Bean，并自动把 YAML 里 flexpool.* 的值塞进去
// 扫描 Starter 包路径 com.flexpool 下的类
@EnableConfigurationProperties(FlexPoolProperties.class)
// 只有启动类标注了 @EnableFlexPool（从而导入 Marker Bean），才会触发自动装配
@ConditionalOnBean(MarkerConfiguration.Marker.class)
public class FlexPoolAutoConfiguration {

    // Spring 加载 FlexPoolAutoConfiguration 时，会扫描里面所有标了 @Bean 的方法；
    // Spring 自动调用这个方法（并把容器里的 FlexPoolProperties 注入到参数里），然后把返回值登记进 Spring 容器托管；
    // 发现返回的对象实现了 BeanPostProcessor 接口，Spring 就会自动把它塞进前面说的 List<BeanPostProcessor> 安检员列表里上岗干活。
    @Bean
    // Spring 必须最早把所有 BeanPostProcessor 造出来；
    // 如果 @Bean 方法是普通实例方法，Spring 为了调它，就得提前把外层 FlexPoolAutoConfiguration 也实例化了，
    //  导致外层类错过其他 BeanPostProcessor 的处理（所以 Spring 会弹警告）；
    // 加上 static 后，Spring 可以直接按类调用这个方法造出安检员，不需要提前实例化外层配置类，这是 Spring 官方推荐的标准写法。
    public static FlexPoolBeanPostProcessor flexPoolBeanPostProcessor(FlexPoolProperties properties) {
        return new FlexPoolBeanPostProcessor(properties);
    }

    @Bean
    public FlexPoolRefresher flexPoolRefresher() {
        return new FlexPoolRefresher();
    }

    @Bean
    // ConditionalOnMissingBean 容器里还没有这个类型的 Bean 时，才创建一个
    @ConditionalOnMissingBean
    // 兜底 由 springboot 提醒
    public FlexPoolAlarmNotifier flexPoolAlarmNotifier() {
        return new LogFlexPoolAlarmNotifier();
    }

    // Spring 托管 Bean 生命周期 在 initMethod 时候调用 start 方法 destroyMethod 调用 stop 方法
    // 可配置多个不同的 notifier
    @Bean(initMethod = "start", destroyMethod = "stop")
    public FlexPoolAlarmChecker flexPoolAlarmChecker(List<FlexPoolAlarmNotifier> alarmNotifiers) {
        return new FlexPoolAlarmChecker(alarmNotifiers);
    }

    @Bean
    @ConditionalOnMissingBean
    public FlexPoolMonitorCollector flexPoolMonitorCollector() {
        return new LogFlexPoolMonitorCollector();
    }

    @Bean(initMethod = "start", destroyMethod = "stop")
    public FlexPoolMonitor flexPoolMonitor(FlexPoolProperties properties,
                                           List<FlexPoolMonitorCollector> collectors) {
        return new FlexPoolMonitor(properties.getMonitor(), collectors);
    }

    // 后续还会在这里注册：
    // - 优雅停机监听器（ContextClosedEvent）
    // - 本地控制台 API
}
