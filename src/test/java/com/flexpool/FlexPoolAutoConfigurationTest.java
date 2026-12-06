package com.flexpool;

import com.flexpool.config.FlexPoolAutoConfiguration;
import com.flexpool.config.FlexPoolProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Spring Boot 3 Starter 自动装配验证测试。
 * ApplicationContextRunner 是 Spring Boot 官方专门用来测 Starter 条件装配的轻量容器。
 */
class FlexPoolAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(FlexPoolAutoConfiguration.class));

    @Test
    void shouldAutoConfigureAndBindPropertiesByDefault() {
        contextRunner
                .withPropertyValues(
                        "flexpool.executors[0].thread-pool-id=order-pool",
                        "flexpool.executors[0].core-pool-size=4",
                        "flexpool.executors[0].maximum-pool-size=8",
                        "flexpool.executors[0].queue-capacity=256"
                )
                .run(context -> {
                    assertTrue(context.containsBean(FlexPoolAutoConfiguration.class.getName()));
                    FlexPoolProperties props = context.getBean(FlexPoolProperties.class);
                    assertTrue(props.isEnabled());
                    assertEquals(1, props.getExecutors().size());
                    assertEquals("order-pool", props.getExecutors().getFirst().getThreadPoolId());
                    assertEquals(4, props.getExecutors().getFirst().getCorePoolSize());
                    assertNotNull(props.getExecutors().getFirst().getAlarm());
                });
    }

    @Test
    void shouldSkipAutoConfigurationWhenDisabled() {
        contextRunner
                .withPropertyValues("flexpool.enabled=false")
                .run(context -> assertFalse(context.containsBean(FlexPoolAutoConfiguration.class.getName())));
    }
}
