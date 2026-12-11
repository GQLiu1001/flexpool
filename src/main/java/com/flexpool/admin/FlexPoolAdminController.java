package com.flexpool.admin;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.flexpool.config.FlexPoolProperties;
import com.flexpool.config.YamlConfigParser;
import com.flexpool.config.event.FlexPoolConfigUpdateEvent;
import com.flexpool.core.config.ThreadPoolExecutorProperties;
import com.flexpool.core.executor.FlexPoolRefresher;
import com.flexpool.core.executor.FlexPoolRegistry;
import com.flexpool.core.executor.ThreadPoolExecutorHolder;
import com.flexpool.core.monitor.ThreadPoolRuntimeInfo;
import com.flexpool.web.WebThreadPoolConfig;
import com.flexpool.web.WebThreadPoolService;
import com.flexpool.web.WebThreadPoolState;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * FlexPool 内置控制台 REST API（零中间件，替代 Nacos + 独立 Dashboard 服务）。
 * <p>
 * 页面入口：/flexpool/index.html（静态资源打包在 META-INF/resources/flexpool 下）。
 * <p>
 * 内部使用独立的驼峰 {@link ObjectMapper} 序列化/反序列化，彻底隔离宿主应用的
 * {@code spring.jackson.property-naming-strategy}（如 SNAKE_CASE）配置，确保内置页面开箱即用。
 */
@RestController
@RequestMapping("/flexpool/api")
public class FlexPoolAdminController {

    private final FlexPoolRefresher refresher;
    private final ApplicationEventPublisher eventPublisher;
    /** Web 容器线程池服务是可选的（非 Tomcat 环境没有），用 ObjectProvider 安全获取 */
    private final ObjectProvider<WebThreadPoolService> webThreadPoolService;
    /** 控制台专用驼峰 ObjectMapper，避免受业务方全局 Jackson 命名策略（如 SNAKE_CASE）影响 */
    private final ObjectMapper adminMapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public FlexPoolAdminController(FlexPoolRefresher refresher,
                                   ApplicationEventPublisher eventPublisher,
                                   ObjectProvider<WebThreadPoolService> webThreadPoolService) {
        this.refresher = refresher;
        this.eventPublisher = eventPublisher;
        this.webThreadPoolService = webThreadPoolService;
    }

    /**
     * 1. 查询所有已注册业务动态线程池的实时快照（按 threadPoolId 排序，方便前端稳定展示）。
     */
    @GetMapping(value = "/pools", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> listPools() {
        List<ThreadPoolRuntimeInfo> pools = FlexPoolRegistry.getAllHolders().stream()
                .map(ThreadPoolRuntimeInfo::from)
                .sorted(Comparator.comparing(ThreadPoolRuntimeInfo::getThreadPoolId))
                .toList();
        return okJson(pools);
    }

    /**
     * 2. 热更新单个线程池（只传需要修改的字段，null 字段保持原值）。
     */
    @PutMapping(value = "/pools/{threadPoolId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> updatePool(@PathVariable String threadPoolId,
                                             @RequestBody String rawJson) {
        // 2.1 线程池不存在直接返回 404
        ThreadPoolExecutorHolder holder = FlexPoolRegistry.getHolder(threadPoolId);
        if (holder == null) {
            return statusJson(404, Map.of("message", "Thread pool not found: " + threadPoolId));
        }
        ThreadPoolExecutorProperties request;
        try {
            request = adminMapper.readValue(rawJson, ThreadPoolExecutorProperties.class);
        } catch (JsonProcessingException ex) {
            return statusJson(400, Map.of("message", "Invalid JSON payload: " + ex.getOriginalMessage()));
        }
        // 2.2 以路径上的 ID 为准，防止请求体里的 ID 被篡改；alarm 置空避免 @Builder.Default 默认值覆盖已有告警配置
        request.setThreadPoolId(threadPoolId);
        if (request.getAlarm() != null && isDefaultAlarm(request.getAlarm())) {
            request.setAlarm(null);
        }
        try {
            // 2.3 复用并发安全刷新引擎（加锁 + Diff + 安全顺序改参 + 审计日志）
            boolean changed = refresher.refresh(request);
            return okJson(Map.of(
                    "changed", changed,
                    "pool", ThreadPoolRuntimeInfo.from(FlexPoolRegistry.getHolder(threadPoolId))));
        } catch (IllegalArgumentException ex) {
            // 2.4 参数非法（如 core > max）返回 400
            return statusJson(400, Map.of("message", ex.getMessage()));
        }
    }

    /**
     * 3. 粘贴整份 YAML 一键刷新：发布配置变更事件，业务池 + Tomcat 池的观察者同时响应。
     */
    @PostMapping(value = "/refresh-yaml", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> refreshByYaml(@RequestBody String yamlContent) {
        FlexPoolProperties parsed = YamlConfigParser.parse(yamlContent);
        eventPublisher.publishEvent(new FlexPoolConfigUpdateEvent(this, parsed));
        return okJson(Map.of(
                "executors", parsed.getExecutors().size(),
                "web", parsed.getWeb() != null));
    }

    /**
     * 4. 查询 Web 容器（Tomcat）线程池状态；非 Web 容器环境或尚未绑定时返回 404。
     */
    @GetMapping(value = "/web-pool", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> getWebPool() {
        WebThreadPoolService service = webThreadPoolService.getIfAvailable();
        if (service == null) {
            return statusJson(404, Map.of("message", "Web container thread pool is not available"));
        }
        try {
            WebThreadPoolState state = service.getRuntimeState();
            return okJson(state);
        } catch (IllegalStateException ex) {
            return statusJson(404, Map.of("message", ex.getMessage()));
        }
    }

    /**
     * 5. 热更新 Web 容器（Tomcat）线程池。
     */
    @PutMapping(value = "/web-pool", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> updateWebPool(@RequestBody String rawJson) {
        WebThreadPoolService service = webThreadPoolService.getIfAvailable();
        if (service == null) {
            return statusJson(404, Map.of("message", "Web container thread pool is not available"));
        }
        WebThreadPoolConfig config;
        try {
            config = adminMapper.readValue(rawJson, WebThreadPoolConfig.class);
        } catch (JsonProcessingException ex) {
            return statusJson(400, Map.of("message", "Invalid JSON payload: " + ex.getOriginalMessage()));
        }
        try {
            service.updateThreadPool(config);
            return okJson(service.getRuntimeState());
        } catch (IllegalArgumentException ex) {
            return statusJson(400, Map.of("message", ex.getMessage()));
        } catch (IllegalStateException ex) {
            return statusJson(404, Map.of("message", ex.getMessage()));
        }
    }

    private ResponseEntity<String> okJson(Object body) {
        return statusJson(200, body);
    }

    private ResponseEntity<String> statusJson(int status, Object body) {
        try {
            return ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(adminMapper.writeValueAsString(body));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize FlexPool admin response", ex);
        }
    }

    /** 判断是否为 Jackson 反序列化时 @Builder.Default 自动塞进来的默认告警配置（前端没传 alarm） */
    private boolean isDefaultAlarm(ThreadPoolExecutorProperties.AlarmConfig alarm) {
        ThreadPoolExecutorProperties.AlarmConfig defaults = new ThreadPoolExecutorProperties.AlarmConfig();
        return alarm.equals(defaults);
    }
}
