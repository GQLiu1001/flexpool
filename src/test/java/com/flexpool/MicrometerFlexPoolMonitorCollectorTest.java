package com.flexpool;

import com.flexpool.config.FlexPoolAutoConfiguration;
import com.flexpool.config.annotation.EnableFlexPool;
import com.flexpool.core.monitor.MicrometerFlexPoolMonitorCollector;
import com.flexpool.core.monitor.ThreadPoolRuntimeInfo;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Micrometer Gauge 指标采集器验收测试。
 */
class MicrometerFlexPoolMonitorCollectorTest {

    @Test
    void shouldRegisterAllTenGaugesAndUpdateValuesInPlaceWithoutNaN() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerFlexPoolMonitorCollector collector = new MicrometerFlexPoolMonitorCollector(registry, "order-service");

        // 1. 首次采集：注册全部 10 个 Gauge 指标并带上多维标签
        ThreadPoolRuntimeInfo snapshot1 = ThreadPoolRuntimeInfo.builder()
                .threadPoolId("order-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .currentPoolSize(2)
                .activePoolSize(1)
                .largestPoolSize(3)
                .completedTaskCount(10L)
                .workQueueSize(3)
                .workQueueCapacity(10)
                .workQueueRemainingCapacity(7)
                .rejectCount(1L)
                .build();
        collector.collect(snapshot1);

        assertEquals(10, registry.getMeters().size());
        assertGaugeValue(registry, "flexpool.core.size", "order-pool", "order-service", 2.0);
        assertGaugeValue(registry, "flexpool.maximum.size", "order-pool", "order-service", 4.0);
        assertGaugeValue(registry, "flexpool.active.size", "order-pool", "order-service", 1.0);
        assertGaugeValue(registry, "flexpool.queue.size", "order-pool", "order-service", 3.0);
        assertGaugeValue(registry, "flexpool.queue.capacity", "order-pool", "order-service", 10.0);
        assertGaugeValue(registry, "flexpool.reject.count", "order-pool", "order-service", 1.0);

        // 2. 第二次采集：原地更新缓存对象，不重复注册 Gauge，且 GC 后不会出现 NaN
        ThreadPoolRuntimeInfo snapshot2 = ThreadPoolRuntimeInfo.builder()
                .threadPoolId("order-pool")
                .corePoolSize(6)
                .maximumPoolSize(12)
                .currentPoolSize(8)
                .activePoolSize(5)
                .largestPoolSize(9)
                .completedTaskCount(25L)
                .workQueueSize(8)
                .workQueueCapacity(50)
                .workQueueRemainingCapacity(42)
                .rejectCount(4L)
                .build();
        collector.collect(snapshot2);
        System.gc();

        assertEquals(10, registry.getMeters().size());
        assertGaugeValue(registry, "flexpool.core.size", "order-pool", "order-service", 6.0);
        assertGaugeValue(registry, "flexpool.maximum.size", "order-pool", "order-service", 12.0);
        assertGaugeValue(registry, "flexpool.active.size", "order-pool", "order-service", 5.0);
        assertGaugeValue(registry, "flexpool.queue.size", "order-pool", "order-service", 8.0);
        assertGaugeValue(registry, "flexpool.queue.capacity", "order-pool", "order-service", 50.0);
        assertGaugeValue(registry, "flexpool.completed.task.count", "order-pool", "order-service", 25.0);
        assertGaugeValue(registry, "flexpool.reject.count", "order-pool", "order-service", 4.0);
    }

    @Test
    void shouldAutoConfigureMicrometerCollectorWhenMeterRegistryPresent() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(FlexPoolAutoConfiguration.class))
                .withUserConfiguration(MicrometerEnabledApp.class)
                .withPropertyValues("spring.application.name=payment-service")
                .run(context -> {
                    assertTrue(context.containsBean("micrometerFlexPoolMonitorCollector"));
                    assertNotNull(context.getBean(MicrometerFlexPoolMonitorCollector.class));
                });
    }

    @EnableFlexPool
    @Configuration(proxyBeanMethods = false)
    static class MicrometerEnabledApp {
        @Bean
        public MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }

    private void assertGaugeValue(SimpleMeterRegistry registry,
                                  String metricName,
                                  String poolId,
                                  String appName,
                                  double expected) {
        Gauge gauge = registry.find(metricName)
                .tag(MicrometerFlexPoolMonitorCollector.POOL_ID_TAG, poolId)
                .tag(MicrometerFlexPoolMonitorCollector.APP_NAME_TAG, appName)
                .gauge();
        assertNotNull(gauge, "Gauge not found: " + metricName);
        assertEquals(expected, gauge.value(), 0.0001, "Unexpected value for " + metricName);
    }
}
