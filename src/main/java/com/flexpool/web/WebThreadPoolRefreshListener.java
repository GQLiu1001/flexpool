package com.flexpool.web;

import com.flexpool.config.FlexPoolProperties;
import com.flexpool.config.event.FlexPoolConfigUpdateEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;

import java.util.Objects;

/**
 * Web 容器线程池配置变更监听器（观察者模式中的“观察者 2”）。
 * <p>
 * 与业务线程池的 {@link com.flexpool.core.executor.FlexPoolRefresher} 并列监听同一个
 * {@link FlexPoolConfigUpdateEvent}，实现“一次配置变更事件发布 -> 业务池与 Tomcat 池各自独立刷新”，
 * 配置刷新器无需知道、也无需依赖 Web 容器模块。
 */
@Slf4j
@RequiredArgsConstructor
public class WebThreadPoolRefreshListener {

    private final WebThreadPoolService webThreadPoolService;

    /**
     * 监听 Spring 容器广播的线程池配置变更事件。
     */
    @EventListener
    // Spring 启动扫完所有 Bean，发现谁的方法上贴了 @EventListener，就看它的 参数类型 ，登记进容器的广播表：
    // FlexPoolConfigUpdateEvent.class
    //    ├──▶ FlexPoolRefresher.onConfigUpdate(...)
    //    └──▶ WebThreadPoolRefreshListener.onConfigUpdate(...)
    // Spring 的 @EventListener 本质上就是容器帮你自动维护了一份 List<Consumer<FlexPoolConfigUpdateEvent>>
    // FlexPoolConfigUpdateEvent 的对象到时候 publishEvent() 这些就会收到
    public void onConfigUpdate(FlexPoolConfigUpdateEvent event) {
        // 1. 取出变更事件中的 flexpool.web 配置块；未配置则直接跳过
        if (event == null || event.getFlexPoolProperties() == null) {
            return;
        }
        FlexPoolProperties properties = event.getFlexPoolProperties();
        WebThreadPoolConfig remoteWebConfig = properties.getWeb();
        if (remoteWebConfig == null) {
            return;
        }

        // 2. 读取当前 Web 容器线程池的运行态快照（若容器尚未初始化完成则记录日志跳过）
        WebThreadPoolState currentState;
        try {
            currentState = webThreadPoolService.getRuntimeState();
        } catch (IllegalStateException ex) {
            log.warn("[FlexPool Web] Skip web thread pool refresh because executor is not ready: {}", ex.getMessage());
            return;
        }

        // 3. 逐项对比非空字段是否发生实质性变化（无变化则幂等跳过，避免无效刷日志和加锁）
        if (!hasDifference(currentState, remoteWebConfig)) {
            return;
        }

        // 4. 委托具体 Web 容器适配器执行安全顺序热调参
        webThreadPoolService.updateThreadPool(remoteWebConfig);
    }

    private boolean hasDifference(WebThreadPoolState current, WebThreadPoolConfig remote) {
        return isChanged(current.getCorePoolSize(), remote.getCorePoolSize())
                || isChanged(current.getMaximumPoolSize(), remote.getMaximumPoolSize())
                || isChanged(current.getKeepAliveTime(), remote.getKeepAliveTime());
    }

    private <T> boolean isChanged(T before, T after) {
        return after != null && !Objects.equals(before, after);
    }
}
