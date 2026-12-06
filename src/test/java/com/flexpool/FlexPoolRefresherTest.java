package com.flexpool;

import com.flexpool.config.FlexPoolProperties;
import com.flexpool.config.YamlConfigParser;
import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.core.executor.FlexPoolRefresher;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.toolkit.FlexThreadPoolBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 运行时动态热刷新、YAML Binder 解析与并发安全验收测试。
 */
class FlexPoolRefresherTest {

    private final FlexPoolRefresher refresher = new FlexPoolRefresher();

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.getAllHolders().forEach(h -> h.getExecutor().shutdownNow());
        FlexPoolRegistry.clear();
    }

    @Test
    void shouldHotRefreshAndSupportPartialUpdateAndIdempotency() {
        ThreadPoolExecutor executor = FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("order-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .keepAliveTime(30L)
                .rejectedHandler(new ThreadPoolExecutor.AbortPolicy())
                .build();

        ThreadPoolExecutorProperties initialProps = ThreadPoolExecutorProperties.builder()
                .threadPoolId("order-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .keepAliveTime(30L)
                .allowCoreThreadTimeOut(false)
                .rejectedHandler("AbortPolicy")
                .build();
        FlexPoolRegistry.putHolder("order-pool", executor, initialProps);

        // 1. 扩容（newCore=8 > oldMax=4，验证先设 max 再设 core）+ 切换拒绝策略
        ThreadPoolExecutorProperties scaleUp = ThreadPoolExecutorProperties.builder()
                .threadPoolId("order-pool")
                .corePoolSize(8)
                .maximumPoolSize(16)
                .keepAliveTime(90L)
                .allowCoreThreadTimeOut(true)
                .rejectedHandler("CallerRunsPolicy")
                .build();
        assertTrue(refresher.refresh(scaleUp));
        assertEquals(8, executor.getCorePoolSize());
        assertEquals(16, executor.getMaximumPoolSize());
        assertEquals(90L, executor.getKeepAliveTime(TimeUnit.SECONDS));
        assertTrue(executor.allowsCoreThreadTimeOut());
        assertInstanceOf(ThreadPoolExecutor.CallerRunsPolicy.class, executor.getRejectedExecutionHandler());

        // 2. 幂等校验：再次提交完全相同的配置应直接跳过返回 false
        assertFalse(refresher.refresh(scaleUp));

        // 3. 部分字段更新：只改 corePoolSize=6，原有 maximumPoolSize=16 和 CallerRunsPolicy 应完整保留
        ThreadPoolExecutorProperties partial = ThreadPoolExecutorProperties.builder()
                .threadPoolId("order-pool")
                .corePoolSize(6)
                .build();
        assertTrue(refresher.refresh(partial));
        assertEquals(6, executor.getCorePoolSize());
        assertEquals(16, executor.getMaximumPoolSize());
        assertEquals(16, FlexPoolRegistry.getHolder("order-pool").getExecutorProperties().getMaximumPoolSize());
        assertEquals("CallerRunsPolicy", FlexPoolRegistry.getHolder("order-pool").getExecutorProperties().getRejectedHandler());
    }

    @Test
    void shouldParseYamlAndBatchRefreshRunningPool() {
        ThreadPoolExecutor executor = FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("notify-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .build();
        FlexPoolRegistry.putHolder("notify-pool", executor, ThreadPoolExecutorProperties.builder()
                .threadPoolId("notify-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .build());

        String yaml = """
                flexpool:
                  executors:
                    - thread-pool-id: notify-pool
                      core-pool-size: 6
                      maximum-pool-size: 12
                      keep-alive-time: 120
                      rejected-handler: DiscardOldestPolicy
                """;
        FlexPoolProperties parsed = YamlConfigParser.parse(yaml);
        assertEquals(1, refresher.refreshAll(parsed.getExecutors()));
        assertEquals(6, executor.getCorePoolSize());
        assertEquals(12, executor.getMaximumPoolSize());
        assertInstanceOf(ThreadPoolExecutor.DiscardOldestPolicy.class, executor.getRejectedExecutionHandler());
    }

    @Test
    void shouldSerializeConcurrentRefreshesSafely() throws Exception {
        ThreadPoolExecutor executor = FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("concurrent-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .build();
        FlexPoolRegistry.putHolder("concurrent-pool", executor, ThreadPoolExecutorProperties.builder()
                .threadPoolId("concurrent-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .build());

        int threads = 8;
        ExecutorService callers = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                final int core = (i % 2 == 0) ? 2 : 10;
                final int max = (i % 2 == 0) ? 4 : 20;
                futures.add(callers.submit(() -> {
                    start.await();
                    for (int round = 0; round < 20; round++) {
                        refresher.refresh(ThreadPoolExecutorProperties.builder()
                                .threadPoolId("concurrent-pool")
                                .corePoolSize(core)
                                .maximumPoolSize(max)
                                .build());
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.SECONDS);
            }
            // 无论哪组并发刷新最后落盘，线程池与 Holder 快照必须始终保持严格一致
            ThreadPoolExecutorProperties finalSnap = FlexPoolRegistry.getHolder("concurrent-pool").getExecutorProperties();
            assertEquals(finalSnap.getCorePoolSize(), executor.getCorePoolSize());
            assertEquals(finalSnap.getMaximumPoolSize(), executor.getMaximumPoolSize());
        } finally {
            callers.shutdownNow();
        }
    }
}
