package com.flexpool;

import com.flexpool.config.FlexPoolAutoConfiguration;
import com.flexpool.config.FlexPoolProperties;
import com.flexpool.config.annotation.EnableFlexPool;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Spring Boot 3 Starter 可插拔开关验收测试：
 * 1. 未标 @EnableFlexPool -> 不装配；
 * 2. 标了 @EnableFlexPool -> 自动装配并绑定 YAML。
 */
class FlexPoolAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(FlexPoolAutoConfiguration.class));

    @EnableFlexPool
    @Configuration(proxyBeanMethods = false)
    static class EnabledAppConfig {
    }

    @Test
    void shouldSkipAutoConfigurationWithoutEnableAnnotation() {
        contextRunner.run(context ->
                assertFalse(context.containsBean(FlexPoolAutoConfiguration.class.getName())));
    }

    @Test
    void shouldAutoConfigureAndBindPropertiesWhenEnabled() {
        contextRunner
                .withUserConfiguration(EnabledAppConfig.class)
                .withPropertyValues(
                        "flexpool.executors[0].thread-pool-id=order-pool",
                        "flexpool.executors[0].core-pool-size=4",
                        "flexpool.executors[0].maximum-pool-size=8",
                        "flexpool.executors[0].queue-capacity=256"
                )
                .run(context -> {
                    assertTrue(context.containsBean(FlexPoolAutoConfiguration.class.getName()));
                    FlexPoolProperties props = context.getBean(FlexPoolProperties.class);
                    assertEquals(1, props.getExecutors().size());
                    assertEquals("order-pool", props.getExecutors().getFirst().getThreadPoolId());
                    assertEquals(4, props.getExecutors().getFirst().getCorePoolSize());
                    assertNotNull(props.getExecutors().getFirst().getAlarm());
                });
    }
}
