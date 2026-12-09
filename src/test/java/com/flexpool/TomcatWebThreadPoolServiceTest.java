package com.flexpool;

import com.flexpool.web.TomcatWebThreadPoolService;
import com.flexpool.web.WebThreadPoolConfig;
import com.flexpool.web.WebThreadPoolState;
import org.apache.tomcat.util.threads.TaskQueue;
import org.apache.tomcat.util.threads.ThreadPoolExecutor;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tomcat Web 容器线程池动态调参验收测试。
 */
class TomcatWebThreadPoolServiceTest {

    @Test
    void shouldSafelyScaleUpScaleDownAndInspectTomcatThreadPool() {
        // 使用真实的 Apache Tomcat ThreadPoolExecutor + TaskQueue
        TaskQueue taskQueue = new TaskQueue(100);
        ThreadPoolExecutor tomcatExecutor = new ThreadPoolExecutor(
                2, 4, 60L, TimeUnit.SECONDS, taskQueue);
        taskQueue.setParent(tomcatExecutor);

        TomcatWebThreadPoolService service = new TomcatWebThreadPoolService(null);
        service.bindExecutor(tomcatExecutor);

        try {
            assertEquals("Tomcat", service.getWebContainerType());

            // 1. 扩容：newCore(16) > oldMax(4)，必须先扩 max 再扩 core，不抛异常
            service.updateThreadPool(WebThreadPoolConfig.builder()
                    .corePoolSize(16)
                    .maximumPoolSize(32)
                    .keepAliveTime(120L)
                    .build());

            WebThreadPoolState scaledUp = service.getRuntimeState();
            assertEquals("Tomcat", scaledUp.getContainerType());
            assertEquals(16, scaledUp.getCorePoolSize());
            assertEquals(32, scaledUp.getMaximumPoolSize());
            assertEquals(120L, scaledUp.getKeepAliveTime());
            assertEquals("TaskQueue", scaledUp.getWorkQueueName());
            assertEquals(100, scaledUp.getWorkQueueCapacity());

            // 2. 缩容：newMax(8) < oldCore(16)，必须先缩 core 再缩 max，不抛异常
            service.updateThreadPool(WebThreadPoolConfig.builder()
                    .corePoolSize(4)
                    .maximumPoolSize(8)
                    .build());

            WebThreadPoolState scaledDown = service.getRuntimeState();
            assertEquals(4, scaledDown.getCorePoolSize());
            assertEquals(8, scaledDown.getMaximumPoolSize());
            // 未传 keepAliveTime 时应保留之前的 120s
            assertEquals(120L, scaledDown.getKeepAliveTime());
        } finally {
            tomcatExecutor.shutdownNow();
        }
    }

    @Test
    void shouldRejectInvalidCoreGreaterThanMaxWithoutCorruptingPool() {
        TaskQueue taskQueue = new TaskQueue(50);
        ThreadPoolExecutor tomcatExecutor = new ThreadPoolExecutor(
                4, 8, 60L, TimeUnit.SECONDS, taskQueue);
        taskQueue.setParent(tomcatExecutor);

        TomcatWebThreadPoolService service = new TomcatWebThreadPoolService(null);
        service.bindExecutor(tomcatExecutor);

        try {
            assertThrows(IllegalArgumentException.class, () ->
                    service.updateThreadPool(WebThreadPoolConfig.builder()
                            .corePoolSize(20)
                            .maximumPoolSize(10)
                            .build()));

            // 校验失败不应破坏原有参数
            assertEquals(4, tomcatExecutor.getCorePoolSize());
            assertEquals(8, tomcatExecutor.getMaximumPoolSize());
        } finally {
            tomcatExecutor.shutdownNow();
        }
    }
}
