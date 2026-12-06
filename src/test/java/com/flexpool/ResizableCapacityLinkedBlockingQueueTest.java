package com.flexpool;

import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.core.executor.FlexPoolRefresher;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.support.ResizableCapacityLinkedBlockingQueue;
import com.flexpool.core.toolkit.FlexThreadPoolBuilder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 可变容量阻塞队列核心并发场景测试（验证第 12 节全部痛点）：
 * 1. 满队扩容后，自动唤醒卡在 put() 的阻塞线程；
 * 2. 缩容至小于当前元素数时，不丢存量元素，且严格拦住超额入队，直到消费到低于新容量后恢复；
 * 3. 与 FlexPoolRefresher 联动实现线程池队列容量运行时热更新。
 */
class ResizableCapacityLinkedBlockingQueueTest {

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.getAllHolders().forEach(h -> h.getExecutor().shutdownNow());
        FlexPoolRegistry.clear();
    }

    @Test
    void expandingCapacityShouldWakeUpBlockedPutThread() throws Exception {
        ResizableCapacityLinkedBlockingQueue<String> queue = new ResizableCapacityLinkedBlockingQueue<>(2);
        queue.put("task-1");
        queue.put("task-2");
        assertEquals(0, queue.remainingCapacity());

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch inserted = new CountDownLatch(1);
        Thread producer = new Thread(() -> {
            started.countDown();
            try {
                queue.put("task-3");
                inserted.countDown();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        producer.start();
        assertTrue(started.await(1, TimeUnit.SECONDS));

        // 未扩容前，producer 应阻塞在 notFull.await()，不会入队
        assertFalse(inserted.await(80, TimeUnit.MILLISECONDS));
        assertEquals(2, queue.size());

        // 动态扩容至 4 -> 触发 notFull.signalAll()，阻塞的 producer 立即唤醒并成功入队
        queue.setCapacity(4);
        assertTrue(inserted.await(1, TimeUnit.SECONDS));
        assertEquals(3, queue.size());
        assertEquals(1, queue.remainingCapacity());
        producer.join(1000);
    }

    @Test
    void shrinkingBelowCurrentSizeShouldPreserveExistingAndBlockNewOffersUntilDrained() throws Exception {
        ResizableCapacityLinkedBlockingQueue<String> queue = new ResizableCapacityLinkedBlockingQueue<>(10);
        for (int i = 0; i < 8; i++) {
            assertTrue(queue.offer("task-" + i));
        }

        // 将容量从 10 缩小到 5：已有 8 个任务不能丢，且不能再塞入第 9 个
        queue.setCapacity(5);
        assertEquals(8, queue.size());
        assertEquals(0, queue.remainingCapacity());
        assertFalse(queue.offer("task-8"), "缩容后 count >= capacity，offer 必须立即拒绝");

        // 连续消费 3 个后 size=5（仍等于新容量 5），依然不能入队
        assertEquals("task-0", queue.take());
        assertEquals("task-1", queue.take());
        assertEquals("task-2", queue.take());
        assertEquals(5, queue.size());
        assertFalse(queue.offer("task-8"));

        // 再消费 1 个后 size=4 < 5，恢复可入队
        assertEquals("task-3", queue.take());
        assertEquals(4, queue.size());
        assertEquals(1, queue.remainingCapacity());
        assertTrue(queue.offer("task-8"));
        assertEquals(5, queue.size());
    }

    @Test
    void refresherShouldHotResizePoolQueueCapacityWithoutRestart() {
        ThreadPoolExecutor executor = FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("resize-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .queueCapacity(10)
                .build();

        assertInstanceOf(ResizableCapacityLinkedBlockingQueue.class, executor.getQueue());
        ResizableCapacityLinkedBlockingQueue<?> queue =
                (ResizableCapacityLinkedBlockingQueue<?>) executor.getQueue();
        assertEquals(10, queue.getCapacity());

        FlexPoolRegistry.putHolder("resize-pool", executor, ThreadPoolExecutorProperties.builder()
                .threadPoolId("resize-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .queueCapacity(10)
                .build());

        FlexPoolRefresher refresher = new FlexPoolRefresher();
        boolean refreshed = refresher.refresh(ThreadPoolExecutorProperties.builder()
                .threadPoolId("resize-pool")
                .queueCapacity(200)
                .build());

        assertTrue(refreshed);
        assertEquals(200, queue.getCapacity());
        assertEquals(200, FlexPoolRegistry.getHolder("resize-pool").getExecutorProperties().getQueueCapacity());
    }
}
