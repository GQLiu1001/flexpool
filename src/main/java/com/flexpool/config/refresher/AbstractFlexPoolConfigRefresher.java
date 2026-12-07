package com.flexpool.config.refresher;

import com.flexpool.config.FlexPoolProperties;
import com.flexpool.config.YamlConfigParser;
import com.flexpool.config.event.FlexPoolConfigUpdateEvent;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.ApplicationEventPublisher;

/**
 * 基于模板方法模式的多配置源刷新抽象父类。
 * <p>
 * 固定公共骨架：
 * 1. 应用启动完成后，按固定顺序执行 {@code beforeRegister -> registerListener -> afterRegister}；
 * 2. 子类（如 Nacos / Apollo / 本地文件监听）只需实现 {@link #registerListener()}，
 *    在收到变更通知时回调父类的 {@link #refreshThreadPoolProperties(String)} 即可。
 */
@Slf4j
@AllArgsConstructor(access = AccessLevel.PROTECTED)
public abstract class AbstractFlexPoolConfigRefresher implements ApplicationRunner {

    protected final FlexPoolProperties properties;
    private final ApplicationEventPublisher eventPublisher;

    /**
     * 钩子方法（Hook）：注册监听器之前的扩展点，默认空实现，子类按需覆写。
     */
    protected void beforeRegister() {
    }

    /**
     * 抽象方法：向具体配置源注册变更监听器，强制由子类实现差异化逻辑。
     */
    protected abstract void registerListener() throws Exception;

    /**
     * 钩子方法（Hook）：注册监听器之后的扩展点，默认空实现，子类按需覆写。
     */
    protected void afterRegister() {
    }

    /**
     * 模板方法：定义不可被子类篡改的标准启动流程（注意这里加了 final）。
     */
    @Override
    public final void run(ApplicationArguments args) throws Exception {
        // 按固定顺序依次调用 beforeRegister()、registerListener()、afterRegister()
        beforeRegister();
        registerListener();
        afterRegister();
    }

    /**
     * 公共刷新入口：子类监听到配置变更后统一回调本方法。
     *
     * @param yamlContent 变更后的最新 YAML 配置文本
     */
    public void refreshThreadPoolProperties(String yamlContent) {
        // 1. 使用 YamlConfigParser.parse(yamlContent) 将 YAML 字符串解析为全新的 FlexPoolProperties；
        FlexPoolProperties parsed = YamlConfigParser.parse(yamlContent);
        // 2. 通过 eventPublisher.publishEvent(new FlexPoolConfigUpdateEvent(this, parsed)) 发布配置变更事件。
        eventPublisher.publishEvent(new FlexPoolConfigUpdateEvent(this, parsed));
    }
}
