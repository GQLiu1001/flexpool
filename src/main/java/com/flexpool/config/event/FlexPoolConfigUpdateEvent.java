package com.flexpool.config.event;

import com.flexpool.config.FlexPoolProperties;
import lombok.Getter;
import org.springframework.context.ApplicationEvent;

/**
 * 动态线程池配置变更事件（观察者模式 / Spring 事件机制）。
 * <p>
 * 当任意配置来源（本地文件、后台控制台、Nacos、Apollo 等）收到最新配置并解析后，
 * 发布此事件；所有关心配置变更的监听器（如 {@link com.flexpool.core.executor.FlexPoolRefresher}）
 * 只需标注 {@code @EventListener} 即可自动感知并执行刷新，实现“配置来源”与“刷新动作”彻底解耦。
 */
@Getter
public class FlexPoolConfigUpdateEvent extends ApplicationEvent {

    private final FlexPoolProperties flexPoolProperties;

    public FlexPoolConfigUpdateEvent(Object source, FlexPoolProperties flexPoolProperties) {
        super(source);
        this.flexPoolProperties = flexPoolProperties;
    }
}
