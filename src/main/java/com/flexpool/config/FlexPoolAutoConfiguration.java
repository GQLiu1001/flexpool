package com.flexpool.config;

import com.flexpool.admin.FlexPoolAdminController;
import com.flexpool.core.alarm.FlexPoolAlarmChecker;
import com.flexpool.core.alarm.FlexPoolAlarmNotifier;
import com.flexpool.core.alarm.LogFlexPoolAlarmNotifier;
import com.flexpool.core.executor.FlexPoolRefresher;
import com.flexpool.core.monitor.FlexPoolMonitor;
import com.flexpool.core.monitor.FlexPoolMonitorCollector;
import com.flexpool.core.monitor.LogFlexPoolMonitorCollector;
import com.flexpool.core.monitor.MicrometerFlexPoolMonitorCollector;
import com.flexpool.web.TomcatWebThreadPoolService;
import com.flexpool.web.WebThreadPoolRefreshListener;
import com.flexpool.web.WebThreadPoolService;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.autoconfigure.condition.SearchStrategy;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.web.embedded.tomcat.ConfigurableTomcatWebServerFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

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

    // 对于下面这些方法 Spring 按参数类型去容器里找对应的 Bean 塞给你
    // 这其实就是 IoC 不同于 POJO 承载信息 这些返回去的 Bean 其实是 功能性组件 Service ！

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
    public FlexPoolBannerPrinter flexPoolBannerPrinter(ObjectProvider<BuildProperties> buildProperties) {
        return new FlexPoolBannerPrinter(buildProperties.getIfAvailable());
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

    /**
     * 仅当业务方类路径存在 Micrometer 且容器中有 MeterRegistry（如引入了 Actuator / Prometheus）时，
     * 才自动注册 Micrometer 指标采集器，放在独立静态内部类中避免未引入 Micrometer 时类加载报错。
     * 默认 @Configuration（proxyBeanMethods = true）：
     *  Spring 会给这个配置类生成一个 CGLIB 代理子类，用来拦截 @Bean 方法之间的互相调用（比如你在 beanB()
     *      里直接调 beanA()，代理会保证返回容器里同一个单例，而不是重复 new）。
     * @Configuration(proxyBeanMethods = false)：
     *  告诉 Spring：“我里面的 @Bean 方法都是靠参数注入依赖，不会互相直接调，别浪费时间给我生成 CGLIB 代理类了！”
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(MeterRegistry.class)
    static class MicrometerMonitorConfiguration {

        @Bean
        @ConditionalOnBean(MeterRegistry.class)
        public MicrometerFlexPoolMonitorCollector micrometerFlexPoolMonitorCollector(MeterRegistry meterRegistry,
                                                                                     Environment environment) {
            String appName = environment.getProperty("spring.application.name", "unknown");
            return new MicrometerFlexPoolMonitorCollector(meterRegistry, appName);
        }
    }

    /**
     * 仅当类路径存在 Tomcat + Servlet 且容器采用嵌入式 Tomcat 时，自动装配 Tomcat 线程池管理服务。
     * 同样放在独立静态内部类中，避免非 Web 项目因缺少 Tomcat 类触发 NoClassDefFoundError。
     */
    @Configuration(proxyBeanMethods = false)
    // 多个是逻辑 and
    @ConditionalOnClass(name = {
            "org.apache.catalina.startup.Tomcat",
            "org.apache.coyote.UpgradeProtocol",
            "jakarta.servlet.Servlet"
    })
    static class TomcatWebThreadPoolConfiguration {

        @Bean
        //search = SearchStrategy.CURRENT 限定只在当前 Spring 容器里查找
        @ConditionalOnBean(value = ConfigurableTomcatWebServerFactory.class, search = SearchStrategy.CURRENT)
        public TomcatWebThreadPoolService tomcatWebThreadPoolService(ApplicationContext applicationContext) {
            return new TomcatWebThreadPoolService(applicationContext);
        }

        @Bean
        @ConditionalOnBean(WebThreadPoolService.class)
        @ConditionalOnMissingBean
        public WebThreadPoolRefreshListener webThreadPoolRefreshListener(WebThreadPoolService webThreadPoolService) {
            return new WebThreadPoolRefreshListener(webThreadPoolService);
        }
    }

    /**
     * 仅在 Servlet Web 环境下（存在 Spring MVC DispatcherServlet）自动装配内置控制台 REST API。
     * 访问 /flexpool/index.html 即可打开零依赖可视化监控与热调参大盘。
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnClass(name = "org.springframework.web.servlet.DispatcherServlet")
    static class AdminConsoleConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public FlexPoolAdminController flexPoolAdminController(FlexPoolRefresher refresher,
                                                               ApplicationEventPublisher eventPublisher,
                                                               ObjectProvider<WebThreadPoolService> webThreadPoolService) {
            return new FlexPoolAdminController(refresher, eventPublisher, webThreadPoolService);
        }
    }
}
