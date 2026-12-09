package com.flexpool.web;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.boot.web.server.WebServer;
import org.springframework.context.ApplicationContext;

import java.util.concurrent.Executor;

/**
 * Web 容器线程池抽象基类（模板方法模式）。
 * <p>
 * 1. 实现 {@link ApplicationRunner}：确保在嵌入式 Web 容器（Tomcat/Jetty）完全启动后，
 *    从 {@link WebServerApplicationContext} 拿到运行中的 {@link WebServer}；
 * 2. 将“从具体 WebServer 提取底层 Executor”的差异化逻辑交给子类 {@link #getExecutor(WebServer)} 实现。
 */
@Slf4j
public abstract class AbstractWebThreadPoolService implements WebThreadPoolService, ApplicationRunner {

    private final ApplicationContext applicationContext;

    /** 提取到的底层 Web 容器线程池实例（由子类按各自容器类型强转操作） */
    protected volatile Executor executor;

    protected AbstractWebThreadPoolService(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    /**
     * Spring Boot 应用启动完成回调：提取并缓存底层 Web 容器线程池。
     * 1. 所有 Bean 创建 + 依赖注入 + BeanPostProcessor + initMethod 全部跑完
     *         ▼
     * 2. 嵌入式 Tomcat 启动并监听端口就绪
     *         ▼
     * 3. 自动回调容器里所有 ApplicationRunner#run() / CommandLineRunner#run()  ◀── 就在这！
     *         ▼
     * 4. Spring Boot 启动完成，正式对外接客
     */
    @Override
    public void run(ApplicationArguments args) {
        // 1. 仅在 Servlet/Reactive Web 容器环境下才存在 WebServerApplicationContext
        // 强转之后 堆中的 实例 没有变化，通过新马甲可以不暴露其他东西来获取相关东西（已经做好了方法）
        //  （这就是面向对象里接口隔离 + 多态的实战体现）
        if (!(applicationContext instanceof WebServerApplicationContext webContext)) {
            return;
        }
        // 2. 获取已启动的嵌入式 WebServer（如 TomcatWebServer）
        // Boot 启动 Tomcat 时，ServletWebServerApplicationContext 会把建好的 TomcatWebServer 存进自己的 this.webServer 字段里
        // AnnotationConfigServletWebServerApplicationContext  (实际运行的容器类)
        //        ▲ extends
        //ServletWebServerApplicationContext                  ◀── 就是它实现了 getWebServer()，直接 return this.webServer;
        //        ▲ implements
        //WebServerApplicationContext                         (接口)
        WebServer webServer = webContext.getWebServer();
        if (webServer == null) {
            return;
        }
        // 3. 委托子类提取对应的底层线程池实例并缓存
        this.executor = getExecutor(webServer);
        log.info("[FlexPool Web] Bound {} thread pool executor: {}",
                getWebContainerType(), this.executor != null ? this.executor.getClass().getName() : "null");
    }

    /**
     * 供子类或单元测试直接绑定底层线程池实例。
     */
    public void bindExecutor(Executor executor) {
        this.executor = executor;
    }

    /**
     * 抽象方法：从具体 WebServer 中提取底层线程池实例（由各容器子类分别实现）。
     */
    protected abstract Executor getExecutor(WebServer webServer);
}
