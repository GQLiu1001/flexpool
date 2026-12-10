# FlexPool 完整业务流程图与核心类速查

## 一、全生命周期业务流程图（5 大阶段）

```mermaid
flowchart TD
    %% ================= 阶段一：启动按需装配 =================
    subgraph S1["阶段一：Spring Boot 3 按需自动装配"]
        A1["业务启动类标注 @EnableFlexPool"] --> A2["@Import(MarkerConfiguration) 注册 Marker Bean"]
        A2 --> A3["AutoConfiguration.imports 加载 FlexPoolAutoConfiguration"]
        A3 --> A4["绑定 FlexPoolProperties (application.yaml)"]
        A3 --> A5["FlexPoolBannerPrinter 打印 FLEXPOOL Banner"]
        A3 --> A6["装配核心组件: BeanPostProcessor / Refresher / AlarmChecker / Monitor"]
        A3 --> A7["条件装配可选扩展: Micrometer / Tomcat 适配 / AdminConsole"]
    end

    %% ================= 阶段二：发现与注册 =================
    subgraph S2["阶段二：线程池发现、覆盖与注册"]
        B1["业务声明 @Bean @DynamicThreadPool (FlexThreadPoolBuilder)"] --> B2["创建 FlexThreadPoolExecutor + ResizableCapacityLinkedBlockingQueue + 拒绝计数包装"]
        B2 --> B3["FlexPoolBeanPostProcessor 拦截 Bean 初始化"]
        A4 --> B3
        B3 --> B4["按外部 YAML 覆盖参数 + 写入全局 FlexPoolRegistry (ThreadPoolExecutorHolder)"]
        A7 --> B5["TomcatWebThreadPoolService (ApplicationRunner) 启动后提取 Tomcat Executor"]
    end

    %% ================= 阶段三：并发安全热更新 =================
    subgraph S3["阶段三：运行时热更新（单池 & 观察者广播）"]
        C1["浏览器打开 /flexpool/index.html"] --> C2["FlexPoolAdminController REST API"]
        C3["AbstractFlexPoolConfigRefresher (模板方法可扩展配置源)"] --> C4["YamlConfigParser 解析 YAML"]
        C2 -->|"POST /refresh-yaml"| C4
        C4 --> C5["发布 Spring 事件 FlexPoolConfigUpdateEvent"]
        C2 -->|"PUT /pools/{id}"| C6["FlexPoolRefresher (持 holder.refreshLock 加锁 Diff)"]
        C5 -->|"@EventListener 观察者 1"| C6
        C6 --> C7["安全顺序更新 core/max + setCapacity 扩缩容 + 换拒绝策略 + 审计日志"]
        C5 -->|"@EventListener 观察者 2"| C8["WebThreadPoolRefreshListener 对比差异"]
        C2 -->|"PUT /web-pool"| C9["TomcatWebThreadPoolService 安全顺序热调参"]
        C8 --> C9
    end

    %% ================= 阶段四：异步监控与告警 =================
    subgraph S4["阶段四：后台低频巡检与可观测性"]
        D1["FlexPoolAlarmChecker (单线程守护调度 5s)"] --> D2["遍历 FlexPoolRegistry: 活跃度 / 队列水位 / 拒绝增量"]
        D2 --> D3["AlarmRateLimiter (ConcurrentHashMap.compute 固定窗口防抖)"]
        D3 -->|"放行"| D4["广播 List<FlexPoolAlarmNotifier> (默认 LogFlexPoolAlarmNotifier)"]

        D5["FlexPoolMonitor (单线程守护调度 10s)"] --> D6["ThreadPoolRuntimeInfo.from(holder) 采集快照"]
        D6 --> D7["LogFlexPoolMonitorCollector 输出结构化日志"]
        D6 --> D8["MicrometerFlexPoolMonitorCollector (强引用缓存防 NaN -> Prometheus)"]
    end

    %% ================= 阶段五：优雅停机 =================
    subgraph S5["阶段五：Spring 容器关闭与任务防丢失"]
        E1["收到停机信号 / Spring Context Close"] --> E2["destroyMethod 自动调用 AlarmChecker#stop 与 Monitor#stop"]
        E1 --> E3["Spring 销毁推断自动调用 FlexThreadPoolExecutor#shutdown"]
        E3 --> E4["super.shutdown 拒新放旧 -> awaitTermination 限时等存量任务完成"]
    end

    S1 --> S2
    B4 --> S3
    B5 --> S3
    B4 --> S4
    S2 --> S5
```

## 二、5 个阶段核心类速查

| 阶段 | 核心职责 | 关键类 |
| :--- | :--- | :--- |
| **1. 按需装配** | 零侵入开关、延迟加载、可选依赖隔离 | `EnableFlexPool`、`MarkerConfiguration`、`FlexPoolAutoConfiguration`、`FlexPoolProperties`、`FlexPoolBannerPrinter` |
| **2. 发现注册** | 自动接管动态池、构建可变队列、提取 Tomcat 池 | `FlexThreadPoolBuilder`、`FlexThreadPoolExecutor`、`ResizableCapacityLinkedBlockingQueue`、`FlexPoolBeanPostProcessor`、`FlexPoolRegistry`、`ThreadPoolExecutorHolder` |
| **3. 热更新** | 控制台入口、模板方法扩展、事件一对多广播、细粒度锁刷新 | `index.html`、`FlexPoolAdminController`、`AbstractFlexPoolConfigRefresher`、`YamlConfigParser`、`FlexPoolConfigUpdateEvent`、`FlexPoolRefresher`、`WebThreadPoolRefreshListener`、`TomcatWebThreadPoolService` |
| **4. 监控告警** | 三维阈值巡检、时间窗口防告警风暴、日志 & Prometheus 采集 | `FlexPoolAlarmChecker`、`AlarmRateLimiter`、`FlexPoolAlarmNotifier`、`FlexPoolMonitor`、`ThreadPoolRuntimeInfo`、`MicrometerFlexPoolMonitorCollector` |
| **5. 优雅停机** | 停机自动关调度器、限时消化在途任务防丢失 | `FlexThreadPoolExecutor#shutdown`、`FlexPoolAlarmChecker#stop`、`FlexPoolMonitor#stop` |
