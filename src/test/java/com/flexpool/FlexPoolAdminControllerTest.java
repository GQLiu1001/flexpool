package com.flexpool;

import com.flexpool.admin.FlexPoolAdminController;
import com.flexpool.config.event.FlexPoolConfigUpdateEvent;
import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.core.executor.FlexPoolRefresher;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.FlexThreadPoolExecutor;
import com.flexpool.core.executor.support.ResizableCapacityLinkedBlockingQueue;
import com.flexpool.core.toolkit.FlexThreadPoolBuilder;
import com.flexpool.web.TomcatWebThreadPoolService;
import com.flexpool.web.WebThreadPoolRefreshListener;
import com.flexpool.web.WebThreadPoolService;
import org.apache.tomcat.util.threads.TaskQueue;
import org.apache.tomcat.util.threads.ThreadPoolExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 内置控制台 REST API（MockMvc）验收测试。
 */
class FlexPoolAdminControllerTest {

    private MockMvc mockMvc;
    private FlexThreadPoolExecutor orderPool;
    private ThreadPoolExecutor tomcatExecutor;
    private TomcatWebThreadPoolService tomcatService;

    @BeforeEach
    void setUp() {
        orderPool = (FlexThreadPoolExecutor) FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("order-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .queueCapacity(20)
                .build();
        FlexPoolRegistry.putHolder("order-pool", orderPool, ThreadPoolExecutorProperties.builder()
                .threadPoolId("order-pool")
                .corePoolSize(2)
                .maximumPoolSize(4)
                .queueCapacity(20)
                .rejectedHandler("AbortPolicy")
                .build());

        TaskQueue taskQueue = new TaskQueue(100);
        tomcatExecutor = new ThreadPoolExecutor(4, 8, 60L, TimeUnit.SECONDS, taskQueue);
        taskQueue.setParent(tomcatExecutor);

        tomcatService = new TomcatWebThreadPoolService(null);
        tomcatService.bindExecutor(tomcatExecutor);

        FlexPoolRefresher refresher = new FlexPoolRefresher();
        WebThreadPoolRefreshListener webListener = new WebThreadPoolRefreshListener(tomcatService);

        // 模拟 Spring 事件广播：publishEvent 同时派发给业务池与 Tomcat 池两个观察者
        ApplicationEventPublisher publisher = event -> {
            if (event instanceof FlexPoolConfigUpdateEvent updateEvent) {
                refresher.onConfigUpdate(updateEvent);
                webListener.onConfigUpdate(updateEvent);
            }
        };

        @SuppressWarnings("unchecked")
        ObjectProvider<WebThreadPoolService> webProvider = mock(ObjectProvider.class);
        when(webProvider.getIfAvailable()).thenReturn(tomcatService);

        FlexPoolAdminController controller = new FlexPoolAdminController(refresher, publisher, webProvider);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @AfterEach
    void tearDown() {
        FlexPoolRegistry.getAllHolders().forEach(h -> h.getExecutor().shutdownNow());
        FlexPoolRegistry.clear();
        if (tomcatExecutor != null) {
            tomcatExecutor.shutdownNow();
        }
    }

    @Test
    void shouldListAndHotUpdateBusinessThreadPoolViaRestApi() throws Exception {
        // 1. 查询列表
        mockMvc.perform(get("/flexpool/api/pools"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].threadPoolId").value("order-pool"))
                .andExpect(jsonPath("$[0].corePoolSize").value(2))
                .andExpect(jsonPath("$[0].workQueueCapacity").value(20));

        // 2. 热更新单个池子
        String body = """
                {
                  "corePoolSize": 6,
                  "maximumPoolSize": 12,
                  "queueCapacity": 100,
                  "rejectedHandler": "CallerRunsPolicy"
                }
                """;
        mockMvc.perform(put("/flexpool/api/pools/order-pool")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changed").value(true))
                .andExpect(jsonPath("$.pool.corePoolSize").value(6))
                .andExpect(jsonPath("$.pool.maximumPoolSize").value(12))
                .andExpect(jsonPath("$.pool.workQueueCapacity").value(100))
                .andExpect(jsonPath("$.pool.rejectedHandlerName").value("CallerRunsPolicy"));

        assertEquals(6, orderPool.getCorePoolSize());
        assertEquals(100, ((ResizableCapacityLinkedBlockingQueue<?>) orderPool.getQueue()).getCapacity());

        // 3. 404 与 400 防御校验
        mockMvc.perform(put("/flexpool/api/pools/non-existent")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isNotFound());

        mockMvc.perform(put("/flexpool/api/pools/order-pool")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"corePoolSize\": 30, \"maximumPoolSize\": 10}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void shouldInspectAndHotUpdateTomcatWebPoolViaRestApi() throws Exception {
        mockMvc.perform(get("/flexpool/api/web-pool"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.containerType").value("Tomcat"))
                .andExpect(jsonPath("$.corePoolSize").value(4))
                .andExpect(jsonPath("$.maximumPoolSize").value(8));

        mockMvc.perform(put("/flexpool/api/web-pool")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"corePoolSize\": 12, \"maximumPoolSize\": 24, \"keepAliveTime\": 90}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.corePoolSize").value(12))
                .andExpect(jsonPath("$.maximumPoolSize").value(24))
                .andExpect(jsonPath("$.keepAliveTime").value(90));
    }

    @Test
    void shouldRefreshBothBusinessAndTomcatPoolsViaYamlEndpoint() throws Exception {
        String yaml = """
                flexpool:
                  web:
                    core-pool-size: 16
                    maximum-pool-size: 32
                  executors:
                    - thread-pool-id: order-pool
                      core-pool-size: 8
                      maximum-pool-size: 16
                      queue-capacity: 256
                """;
        mockMvc.perform(post("/flexpool/api/refresh-yaml")
                        .contentType(MediaType.TEXT_PLAIN)
                        .content(yaml))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.executors").value(1))
                .andExpect(jsonPath("$.web").value(true));

        assertEquals(8, orderPool.getCorePoolSize());
        assertEquals(256, ((ResizableCapacityLinkedBlockingQueue<?>) orderPool.getQueue()).getCapacity());
        assertEquals(16, tomcatExecutor.getCorePoolSize());
        assertEquals(32, tomcatExecutor.getMaximumPoolSize());
    }
}
