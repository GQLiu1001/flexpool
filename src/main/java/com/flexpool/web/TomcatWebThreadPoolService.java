package com.flexpool.web;

import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.tomcat.util.threads.ThreadPoolExecutor;
import org.springframework.boot.web.embedded.tomcat.TomcatWebServer;
import org.springframework.boot.web.server.WebServer;
import org.springframework.context.ApplicationContext;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * Tomcat Web 容器线程池动态调参适配实现。
 * <p>
 * 注意 Tomcat 10.1+（Spring Boot 3）的演进：
 * {@code org.apache.tomcat.util.threads.ThreadPoolExecutor} 不再继承 JUC 的 {@code java.util.concurrent.ThreadPoolExecutor}，
 * 而是直接继承 {@code AbstractExecutorService} 并自带相同的方法签名，配合 {@code TaskQueue} 实现“先扩到 maxThreads 再排队”。
 */
@Slf4j
public class TomcatWebThreadPoolService extends AbstractWebThreadPoolService {

    public TomcatWebThreadPoolService(ApplicationContext applicationContext) {
        super(applicationContext);
    }

    @Override
    protected Executor getExecutor(WebServer webServer) {
        // 逐层剥开 Spring Boot 封装：TomcatWebServer -> Tomcat -> Connector -> ProtocolHandler -> Executor
        return ((TomcatWebServer) webServer)
                .getTomcat()
                .getConnector()
                .getProtocolHandler()
                .getExecutor();
    }

    @Override
    public synchronized void updateThreadPool(WebThreadPoolConfig config) {
        if (config == null) {
            return;
        }
        if (!(executor instanceof ThreadPoolExecutor tomcatExecutor)) {
            log.warn("[Tomcat] Executor is not ready or not a ThreadPoolExecutor: {}", executor);
            return;
        }

        // 1. 记录修改前的原始参数，用于安全顺序判断与审计日志
        int originalCore = tomcatExecutor.getCorePoolSize();
        int originalMax = tomcatExecutor.getMaximumPoolSize();
        long originalKeepAlive = tomcatExecutor.getKeepAliveTime(TimeUnit.SECONDS);

        // 2. 计算目标 core / max（未传字段保持原值），并校验合法性（core <= max）
        int targetCore = config.getCorePoolSize() != null ? config.getCorePoolSize() : originalCore;
        int targetMax = config.getMaximumPoolSize() != null ? config.getMaximumPoolSize() : originalMax;
        if (targetCore < 0 || targetMax <= 0 || targetCore > targetMax) {
            throw new IllegalArgumentException(
                    "Invalid Tomcat thread pool size: core=" + targetCore + ", max=" + targetMax);
        }

        // 3. 按安全顺序更新 core / max，防止中间态出现 core > max 触发 IllegalArgumentException
        //    - 扩容（targetCore > originalMax）：先调大 max，再调大 core
        //    - 缩容或同区间调整：先调 core，再调 max
        if (targetCore > originalMax) {
            tomcatExecutor.setMaximumPoolSize(targetMax);
            tomcatExecutor.setCorePoolSize(targetCore);
        } else {
            tomcatExecutor.setCorePoolSize(targetCore);
            tomcatExecutor.setMaximumPoolSize(targetMax);
        }

        // 4. 更新空闲存活时间（单位：秒）
        long targetKeepAlive = originalKeepAlive;
        if (config.getKeepAliveTime() != null) {
            if (config.getKeepAliveTime() < 0) {
                throw new IllegalArgumentException("Invalid keepAliveTime: " + config.getKeepAliveTime());
            }
            tomcatExecutor.setKeepAliveTime(config.getKeepAliveTime(), TimeUnit.SECONDS);
            targetKeepAlive = config.getKeepAliveTime();
        }

        // 5. 打印 “旧值 -> 新值” 变更审计日志
        log.info("[Tomcat] Changed web thread pool: core {}->{}, max {}->{}, keepAlive {}->{}s",
                originalCore, targetCore, originalMax, targetMax, originalKeepAlive, targetKeepAlive);
    }

    @Override
    public WebThreadPoolState getRuntimeState() {
        if (!(executor instanceof ThreadPoolExecutor tomcatExecutor)) {
            throw new IllegalStateException("Tomcat thread pool executor is not initialized yet");
        }
        // 采集配置参数与队列指标
        BlockingQueue<Runnable> queue = tomcatExecutor.getQueue();
        int queueSize = queue.size();
        int remainingCapacity = queue.remainingCapacity();

        return WebThreadPoolState.builder()
                .containerType(getWebContainerType())
                .corePoolSize(tomcatExecutor.getCorePoolSize())
                .maximumPoolSize(tomcatExecutor.getMaximumPoolSize())
                .currentPoolSize(tomcatExecutor.getPoolSize())
                .activePoolSize(tomcatExecutor.getActiveCount())
                .largestPoolSize(tomcatExecutor.getLargestPoolSize())
                .completedTaskCount(tomcatExecutor.getCompletedTaskCount())
                .keepAliveTime(tomcatExecutor.getKeepAliveTime(TimeUnit.SECONDS))
                .workQueueName(queue.getClass().getSimpleName())
                .workQueueSize(queueSize)
                .workQueueRemainingCapacity(remainingCapacity)
                .workQueueCapacity(queueSize + remainingCapacity)
                .rejectedHandlerName(tomcatExecutor.getRejectedExecutionHandler().getClass().getSimpleName())
                .build();
    }

    @Override
    public String getWebContainerType() {
        return "Tomcat";
    }
}
