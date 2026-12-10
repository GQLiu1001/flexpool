package com.flexpool.admin;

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
 * 页面入口：/flexpool/index.html（静态资源打包在 META-INF/resources/flexpool 下）
 */
@RestController
@RequestMapping("/flexpool/api")
public class FlexPoolAdminController {

    private final FlexPoolRefresher refresher;
    private final ApplicationEventPublisher eventPublisher;
    /** Web 容器线程池服务是可选的（非 Tomcat 环境没有），用 ObjectProvider 安全获取 */
    private final ObjectProvider<WebThreadPoolService> webThreadPoolService;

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
    @GetMapping("/pools")
    public List<ThreadPoolRuntimeInfo> listPools() {
        return FlexPoolRegistry.getAllHolders().stream()
                .map(ThreadPoolRuntimeInfo::from)
                .sorted(Comparator.comparing(ThreadPoolRuntimeInfo::getThreadPoolId))
                .toList();
    }

    /**
     * 2. 热更新单个线程池（只传需要修改的字段，null 字段保持原值）。
     */
    @PutMapping("/pools/{threadPoolId}")
    public ResponseEntity<?> updatePool(@PathVariable String threadPoolId,
                                        @RequestBody ThreadPoolExecutorProperties request) {
        // 2.1 线程池不存在直接返回 404
        ThreadPoolExecutorHolder holder = FlexPoolRegistry.getHolder(threadPoolId);
        if (holder == null) {
            return ResponseEntity.status(404).body(Map.of("message", "Thread pool not found: " + threadPoolId));
        }
        // 2.2 以路径上的 ID 为准，防止请求体里的 ID 被篡改；alarm 置空避免 @Builder.Default 默认值覆盖已有告警配置
        request.setThreadPoolId(threadPoolId);
        if (request.getAlarm() != null && isDefaultAlarm(request.getAlarm())) {
            request.setAlarm(null);
        }
        try {
            // 2.3 复用并发安全刷新引擎（加锁 + Diff + 安全顺序改参 + 审计日志）
            boolean changed = refresher.refresh(request);
            return ResponseEntity.ok(Map.of(
                    "changed", changed,
                    "pool", ThreadPoolRuntimeInfo.from(FlexPoolRegistry.getHolder(threadPoolId))));
        } catch (IllegalArgumentException ex) {
            // 2.4 参数非法（如 core > max）返回 400
            return ResponseEntity.badRequest().body(Map.of("message", ex.getMessage()));
        }
    }

    /**
     * 3. 粘贴整份 YAML 一键刷新：发布配置变更事件，业务池 + Tomcat 池的观察者同时响应。
     */
    @PostMapping("/refresh-yaml")
    public ResponseEntity<?> refreshByYaml(@RequestBody String yamlContent) {
        FlexPoolProperties parsed = YamlConfigParser.parse(yamlContent);
        eventPublisher.publishEvent(new FlexPoolConfigUpdateEvent(this, parsed));
        return ResponseEntity.ok(Map.of(
                "executors", parsed.getExecutors().size(),
                "web", parsed.getWeb() != null));
    }

    /**
     * 4. 查询 Web 容器（Tomcat）线程池状态；非 Web 容器环境或尚未绑定时返回 404。
     */
    @GetMapping("/web-pool")
    public ResponseEntity<?> getWebPool() {
        WebThreadPoolService service = webThreadPoolService.getIfAvailable();
        if (service == null) {
            return ResponseEntity.status(404).body(Map.of("message", "Web container thread pool is not available"));
        }
        try {
            WebThreadPoolState state = service.getRuntimeState();
            return ResponseEntity.ok(state);
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(404).body(Map.of("message", ex.getMessage()));
        }
    }

    /**
     * 5. 热更新 Web 容器（Tomcat）线程池。
     */
    @PutMapping("/web-pool")
    public ResponseEntity<?> updateWebPool(@RequestBody WebThreadPoolConfig config) {
        WebThreadPoolService service = webThreadPoolService.getIfAvailable();
        if (service == null) {
            return ResponseEntity.status(404).body(Map.of("message", "Web container thread pool is not available"));
        }
        try {
            service.updateThreadPool(config);
            return ResponseEntity.ok(service.getRuntimeState());
        } catch (IllegalArgumentException ex) {
            return ResponseEntity.badRequest().body(Map.of("message", ex.getMessage()));
        } catch (IllegalStateException ex) {
            return ResponseEntity.status(404).body(Map.of("message", ex.getMessage()));
        }
    }

    /** 判断是否为 Jackson 反序列化时 @Builder.Default 自动塞进来的默认告警配置（前端没传 alarm） */
    private boolean isDefaultAlarm(ThreadPoolExecutorProperties.AlarmConfig alarm) {
        ThreadPoolExecutorProperties.AlarmConfig defaults = new ThreadPoolExecutorProperties.AlarmConfig();
        return alarm.equals(defaults);
    }
}
