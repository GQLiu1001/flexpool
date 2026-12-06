package com.flexpool;

import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.FlexThreadPoolExecutor;
import com.flexpool.core.toolkit.FlexThreadPoolBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.ThreadPoolExecutor;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第 6 节核心基础类验收测试：
 * 完成 FlexPoolRegistry 和 FlexThreadPoolBuilder 的 TODO 后，跑 mvn test 应全部通过。
 */
class FlexThreadPoolBuilderTest {

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.clear();
    }

    @Test
    void shouldBuildDynamicPoolAndRegisterToRegistry() {
        ThreadPoolExecutor executor = FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("order-notify-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .keepAliveTime(30L)
                .queueCapacity(128)
                .awaitTerminationMillis(5000L)
                .build();

        assertInstanceOf(FlexThreadPoolExecutor.class, executor);
        FlexThreadPoolExecutor flex = (FlexThreadPoolExecutor) executor;
        assertEquals("order-notify-pool", flex.getThreadPoolId());
        assertEquals(5000L, flex.getAwaitTerminationMillis());

        ThreadPoolExecutorProperties props = ThreadPoolExecutorProperties.builder()
                .threadPoolId("order-notify-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .queueCapacity(128)
                .build();
        assertNotNull(props.getAlarm(), "@Builder.Default 应保证默认 AlarmConfig 不为 null");

        FlexPoolRegistry.putHolder("order-notify-pool", executor, props);
        assertSame(executor, FlexPoolRegistry.getHolder("order-notify-pool").getExecutor());
        assertEquals(1, FlexPoolRegistry.getAllHolders().size());

        executor.shutdownNow();
    }

    @Test
    void shouldRejectCorePoolSizeGreaterThanMaxPoolSize() {
        assertThrows(IllegalArgumentException.class, () -> FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("bad-pool")
                .corePoolSize(8)
                .maximumPoolSize(4)
                .build());
    }

    @Test
    void shouldRejectDynamicPoolWithoutThreadPoolId() {
        assertThrows(IllegalArgumentException.class, () -> FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .corePoolSize(2)
                .maximumPoolSize(4)
                .build());
    }

    @Test
    void shouldRejectAllowCoreThreadTimeOutWhenKeepAliveIsZero() {
        assertThrows(IllegalArgumentException.class, () -> FlexThreadPoolBuilder.builder()
                .corePoolSize(2)
                .maximumPoolSize(4)
                .keepAliveTime(0L)
                .allowCoreThreadTimeOut(true)
                .build());
    }
}
