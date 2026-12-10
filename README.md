# FlexPool — 轻量级 Spring Boot 3 动态线程池 Starter

**FlexPool** 是一个零外部中间件依赖、单模块、开箱即用的 Spring Boot 3 动态线程池治理 Starter（Java 21 + Spring Boot 3.5）。
支持业务线程池与 Tomcat 10.1+ Web 容器线程池的**运行时无感热调参、阻塞队列动态扩缩容、三维阈值告警与时间窗口限流、日志与 Micrometer/Prometheus 监控、优雅停机任务防丢失**，并内置零依赖可视化控制台（`/flexpool/index.html`）。

---

## 一、快速开始

### 1. 启动类开启按需装配

```java
@SpringBootApplication
@EnableFlexPool
public class DemoApplication {
    public static void main(String[] args) {
        SpringApplication.run(DemoApplication.class, args);
    }
}
```

### 2. 声明动态线程池 Bean

```java
@Configuration
public class ThreadPoolConfig {

    @Bean
    @DynamicThreadPool
    public ThreadPoolExecutor orderNotifyPool() {
        return FlexThreadPoolBuilder.builder()
                .dynamicPool()
                .threadPoolId("order-notify-pool")
                .corePoolSize(4)
                .maximumPoolSize(8)
                .queueCapacity(256)
                .awaitTerminationMillis(30_000L)
                .build();
    }
}
```

### 3. `application.yaml` 配置示例

```yaml
flexpool:
  monitor:
    enable: true
    collect-interval: 10
  web:
    core-pool-size: 20
    maximum-pool-size: 200
    keep-alive-time: 60
  executors:
    - thread-pool-id: order-notify-pool
      core-pool-size: 4
      maximum-pool-size: 16
      queue-capacity: 512
      rejected-handler: CallerRunsPolicy
      keep-alive-time: 60
      allow-core-thread-time-out: false
      notify:
        interval: 5
      alarm:
        enable: true
        queue-threshold: 80
        active-threshold: 80
```

### 4. 打开内置控制台

启动任意引入本 Starter 的 Spring Boot Web 应用后，直接访问：

- **可视化大盘**：`http://localhost:8080/flexpool/index.html`
- **REST API**：
  - `GET /flexpool/api/pools` — 查询全部业务动态线程池实时快照
  - `PUT /flexpool/api/pools/{threadPoolId}` — 热更新单个业务线程池
  - `POST /flexpool/api/refresh-yaml` — 粘贴 YAML 一键广播刷新（业务池 + Tomcat 池同步生效）
  - `GET /flexpool/api/web-pool` & `PUT /flexpool/api/web-pool` — 查询与热更新 Tomcat 线程池

---

## 二、全生命周期架构图

```mermaid
flowchart TD
    A["@EnableFlexPool -> MarkerConfiguration -> FlexPoolAutoConfiguration"] --> B["FlexPoolBeanPostProcessor 发现 @DynamicThreadPool 并注册到 FlexPoolRegistry"]
    A --> C["TomcatWebThreadPoolService (ApplicationRunner) 启动后提取 Tomcat Executor"]
    B --> D["/flexpool/index.html & FlexPoolAdminController / AbstractFlexPoolConfigRefresher"]
    D -->|"单池调参 / YAML 事件广播"| E["FlexPoolConfigUpdateEvent"]
    E -->|"观察者 1"| F["FlexPoolRefresher (ReentrantLock + Diff + 安全改参 + 队列扩缩容)"]
    E -->|"观察者 2"| G["WebThreadPoolRefreshListener -> TomcatWebThreadPoolService"]
    B --> H["FlexPoolAlarmChecker (5s 守护巡检 + AlarmRateLimiter + 多通道通知)"]
    B --> I["FlexPoolMonitor (10s 采集 -> Log / Micrometer Prometheus)"]
    B --> J["Spring 销毁推断 -> FlexThreadPoolExecutor#shutdown (awaitTermination 优雅停机)"]
```

> 详细五阶段流程图与核心类索引见 [notes/architecture-flow.md](notes/architecture-flow.md)。

---

## 三、核心技术方案对比与权衡

### 1. 自动装配开关设计

| 方案 | 加载时机与 `@ConditionalOnMissingBean` | `@SpringBootApplication(exclude)` | 依赖侵入与配置复杂度 |
| :--- | :--- | :--- | :--- |
| **`@EnableFlexPool` + `Marker` + `AutoConfiguration.imports`（本项目采用）** | 严格排在用户配置之后加载，用户自定义 `FlexPoolAlarmNotifier` 等 Bean 可完美覆盖默认实现 | ✅ 支持排除 | 引入 JAR 默认不激活，贴一个注解即按需启用 |
| 直接 `@EnableFlexPool` 里 `@Import(AutoConfiguration)` | 会被当作普通用户配置提前插队加载，可能导致 `@ConditionalOnMissingBean` 误判或排序失效 | ❌ 无法通过 `exclude` 排除 | 少写一个 `MarkerConfiguration`，但丧失 Boot 3 自动装配引擎红利 |
| `application.yaml` 增加 `flexpool.enabled` | 仅启动期求值，运行期修改 YAML 无法热关闭组件 | ✅ 支持 | 与 `@EnableFlexPool` 开关重叠，已精简移除 |

---

### 2. 阻塞队列动态扩缩容方案

| 方案 | JDK 17/21+ 兼容性 | 满队扩容能否唤醒阻塞 `put()` | 缩容后（`count > capacity`）表现 | 存量任务安全性 |
| :--- | :--- | :--- | :--- | :--- |
| **自定义 `ResizableCapacityLinkedBlockingQueue`（本项目采用）** | ✅ 零反射，全版本兼容 | ✅ `setCapacity` 主动调用 `notFull.signalAll()` 唤醒 | ✅ `put`/`offer` 均用 `>=` 拦截，消化至 `< capacity` 后平滑恢复 | ✅ 存量零丢失 |
| 反射修改 JDK `LinkedBlockingQueue.capacity` | ❌ JDK 17+ 模块系统拦截，需加 `--add-opens` | ❌ 只改字段不发 `Condition` 信号，线程永久卡死在 `await()` | ❌ JDK 原生用 `==` 判满，缩容后 `count > capacity` 会直接击穿无限入队 | ✅ 存量不丢，但容量限制失效 |
| 新建队列并替换/重建线程池 | ✅ 兼容 | ⚠️ 需停旧池建新池 | ⚠️ 需迁移任务 | ❌ 切换瞬间易丢任务或产生竞态 |

> 底层单向链表哨兵、双锁读写分离与 `Condition` 推演见 [notes/resizable-blocking-queue.md](notes/resizable-blocking-queue.md)。

---

### 3. 并发热刷新加锁策略

| 方案 | 并发吞吐（多线程池同时刷新） | 锁冲突与内存泄漏风险 | JDK 21 虚拟线程友好度 |
| :--- | :--- | :--- | :--- |
| **每池专属 `holder.getRefreshLock()` (`ReentrantLock`)（本项目采用）** | ✅ 不同线程池完全并行，互不阻塞 | ✅ 锁随 `Holder` 生命周期管理，无额外 Map 泄漏 | ✅ `ReentrantLock` 不会导致虚拟线程 Pinning |
| 方法级 `synchronized` 全局锁 | ❌ 所有线程池串行刷新，粒度过粗 | ✅ 简单无泄漏 | ⚠️ 存在 Pinning 风险 |
| `synchronized (threadPoolId.intern())` | ✅ 按线程池 ID 隔离 | ⚠️ 依赖全局 String Pool，若外部代码也对同名字符串加锁可能意外互斥 | ⚠️ `synchronized` 存在 Pinning 风险 |

---

### 4. `corePoolSize` 与 `maximumPoolSize` 更新顺序

| 场景 | 固定先改 `core` 再改 `max` | 按方向动态排序（本项目采用） |
| :--- | :--- | :--- |
| **扩容**（如 `2/4 → 8/16`） | ❌ JDK 17+ `setCorePoolSize(8)` 校验 `maximumPoolSize(4) < 8` 直接抛 `IllegalArgumentException` | ✅ `targetCore > oldMax` 时**先扩 `max=16`，再改 `core=8`**，零异常 |
| **缩容**（如 `8/16 → 2/4`） | ✅ 先缩 `core=2`，再缩 `max=4` | ✅ `targetCore <= oldMax` 时**先缩 `core=2`，再缩 `max=4`**，零异常 |
| **部分字段更新**（只传 `core` 不传 `max`） | ⚠️ 易把未传字段覆盖成 `null` | ✅ `mergeProperties` 合并非空字段，保留原有元数据快照 |

---

### 5. 拒绝策略计数增强方案

| 方案 | 反射开销与异常透传 | 业务自定义策略兼容性 | 代码复杂度与可读性 |
| :--- | :--- | :--- | :--- |
| **匿名内部类静态包装（本项目采用）** | ✅ 零反射，原始 `RejectedExecutionException` 直接透传；重写 `toString()` 保留真实策略名 | ✅ 凡实现 `RejectedExecutionHandler` 均在 `setRejectedExecutionHandler` 自动包装 | ✅ 约 10 行，极简直观 |
| JDK 动态代理（`InvocationHandler` + `Proxy`） | ⚠️ 有反射调用开销；必须 `catch (InvocationTargetException)` 拆包 `getCause()` 否则吞掉原异常类型 | ✅ 全兼容 | ⚠️ 需额外代理类，对单方法函数式接口偏重 |
| 继承 `AbortPolicy` 等具体策略子类 | ✅ 零反射 | ❌ 无法覆盖业务方自定义策略，且 JDK 4 种策略需写 4 个子类（类爆炸） | ❌ 侵入业务构造代码 |

---

### 6. 告警触发时机、限流与防抖

| 维度 | 方案对比 | 在性能 / 准确性 / 并发方面的表现 |
| :--- | :--- | :--- |
| **拒绝告警时机** | 代理内仅 `AtomicLong + 1`，由定时巡检对比 `current > last`（本项目） **vs** 在 `rejectedExecution()` 里同步发 HTTP 告警 | 同步发告警在高并发打满时会拖垮业务线程并引发告警风暴；异步增量巡检对业务主链路几乎零开销 |
| **同毫秒并发限流** | `ConcurrentHashMap.compute()` 内用局部 `boolean[] allowed` 显式标记（本项目） **vs** 判断 `compute(...) == now` | 高并发同一毫秒内两次调用时，旧值 `v` 恰好等于 `now`，`compute(...) == now` 会误判放行击穿限流；显式 `flag` 彻底杜绝该并发 Bug |
| **无效告警性能优化** | `sendAlarmMessage()` 顶部先过 `AlarmRateLimiter`（本项目） **vs** 先组装完快照再判断限流 | 前置限流被拦截时直接 `return`，跳过 `getActiveCount()` / `getPoolSize()` 等竞争 `mainLock` 的带锁 API，且无需额外 `Supplier` 包装 |
| **多告警通道扩展** | Spring 注入 `List<FlexPoolAlarmNotifier>` + 单通道 `try-catch` 隔离（本项目） **vs** 单 Bean 注入 / 静态 `HashMap` 工厂 | 支持同时接入钉钉、飞书、邮件等多通道且单通道宕机互不影响；零自定义时 `@ConditionalOnMissingBean` 自动兜底日志告警 |

---

### 7. 监控采集与 Micrometer 集成

| 方案 | 内存与 `NaN` 风险 | 依赖污染 | Grafana / PromQL 适配性 |
| :--- | :--- | :--- | :--- |
| **`ConcurrentHashMap` 强引用缓存 + 首次注册 Gauge + 原地 `updateFrom`（本项目采用）** | ✅ 强引用防 GC 回收导致 `WeakReference` 失效返回 `NaN`，且只注册 1 次无重复开销 | ✅ `pom.xml` 标 `<optional>true</optional>` + `@ConditionalOnClass` 嵌套配置类，未引 Actuator 零依赖污染 | ✅ 暴露累计值，直接支持 PromQL `rate()` / `increase()` 任意窗口统计 |
| 每次采集传入新 `ThreadPoolRuntimeInfo` 且无缓存 | ❌ 临时对象被 GC 后，Prometheus 抓取直接返回 `NaN` | — | ❌ 数据断层 |
| 客户端手动算单周期 `DeltaWrapper` | ✅ 无 `NaN` | — | ⚠️ 若 Prometheus 抓取周期与客户端采集周期错位，容易漏采样或重复计入 |

---

### 8. 配置中心解耦与控制台架构

| 架构模式 | 运维与部署成本 | 多实例集群治理 | 扩展性 |
| :--- | :--- | :--- | :--- |
| **内置零中间件控制台 + 观察者事件解耦（本项目采用）** | ✅ 极低（单 JAR 开箱即用，无需部署 Nacos / 独立 Dashboard / Node.js） | ⚠️ 单实例控制台；但已预留 `AbstractFlexPoolConfigRefresher` 模板方法基类，接入 Nacos/Apollo 只需新增 1 个子类 | ✅ 基于 `FlexPoolConfigUpdateEvent` 一对多广播，业务池与 Tomcat 池彻底解耦 |
| 配置中心（Nacos/Apollo）+ 独立 Dashboard 服务 | ❌ 需额外维护配置中心与前后端服务 | ✅ 天然支持多节点集群统一推送与灰度 | ✅ 适合大型微服务集群 |

---

### 9. 优雅停机与任务防丢失

| 方案 | 日常滚动发版/重启表现 | 对 Hotfix 发版速度的影响 | 极端断电 / `kill -9` |
| :--- | :--- | :--- | :--- |
| **重写 `shutdown()` + `awaitTermination` + Spring 自动销毁推断（本项目采用）** | ✅ 停机时拉住容器最多等 `awaitTerminationMillis`，在途和队列存量任务跑完再退出；零 `@PreDestroy` 样板代码 | ✅ K8S 先起新版切流量，且任务提前跑完会立刻返回不死等，不影响 Hotfix 生效 | ❌ 内存队列无法抗断电/强杀 |
| 原生 `ThreadPoolExecutor#shutdown()` | ❌ 非阻塞立刻返回，JVM 毫秒级退出强杀在途任务 | ✅ 极快，但丢任务 | ❌ 丢任务 |
| MQ / 数据库本地消息表 + 幂等重试 | ✅ 持久化不丢 | ✅ 解耦 | ✅ 金融级“绝对不丢”的最终兜底方案 |

---

### 10. Web 容器线程池适配（Tomcat 10.1 / Spring Boot 3）

| 对比维度 | JDK 原生 `ThreadPoolExecutor` | Tomcat `org.apache.tomcat.util.threads.ThreadPoolExecutor` |
| :--- | :--- | :--- |
| **调度策略** | 核心满 → 先入阻塞队列 → 队列满再扩非核心线程（偏 CPU 密集） | 核心满 → 先扩到 `maxThreads` → 线程全满再入 `TaskQueue`（偏 IO 密集，降低 HTTP 响应延迟） |
| **Spring Boot 2 vs 3 差异** | — | Tomcat 9 继承 JUC `ThreadPoolExecutor`；**Tomcat 10.1+（Boot 3）改为直接继承 `AbstractExecutorService`**，强转必须使用 `org.apache.tomcat.util.threads.ThreadPoolExecutor` |

---

### 11. 动态线程池 vs 原生线程池性能影响

- **核心结论**：在轻 / 中 / 高三种并发负载下，动态线程池与原生 `ThreadPoolExecutor` 吞吐（TPS）和平均延迟差异在 **±0.3% 以内（几乎零损耗）**。
- **原因**：监控（10s）与告警（5s）均由独立守护线程低频异步巡检；拒绝计数仅在异常拒绝路径做一次无锁 `AtomicLong.incrementAndGet()`；配置热更新低频异步触发，完全不侵入 `execute()` 主链路。

---

## 四、单元测试验证

项目内置 **39 个单元测试**，全部可在离线模式秒级通过：

```bash
mvn test
```

覆盖范围：
- `FlexThreadPoolBuilderTest`（建造者与参数校验）
- `FlexPoolAutoConfigurationTest`（`@EnableFlexPool` + `Marker` 按需装配）
- `FlexPoolBeanPostProcessorTest`（`@DynamicThreadPool` 发现、外部配置覆盖与注册）
- `FlexPoolRefresherTest`（并发加锁、安全改参顺序、YAML 解析与部分更新合并）
- `ResizableCapacityLinkedBlockingQueueTest`（扩容唤醒 `put()`、平滑缩容 `>=` 拦截、集成热更新）
- `AbstractFlexPoolConfigRefresherTest`（模板方法生命周期 + Spring 事件驱动）
- `FlexPoolAlarmCheckerTest` & `RejectedProxyAlarmTest` & `AlarmRateLimiterTest`（三维告警、故障隔离、拒绝代理计数、同毫秒时间窗口限流）
- `FlexPoolMonitorTest` & `MicrometerFlexPoolMonitorCollectorTest`（运行时快照采集、Micrometer 10 项 Gauge 强引用防 `NaN`）
- `FlexPoolGracefulShutdownTest`（在途任务等待、超时返回、Spring 容器关闭自动销毁推断）
- `TomcatWebThreadPoolServiceTest`（Tomcat 10.1 扩缩容、一对多观察者事件广播）
- `FlexPoolAdminControllerTest`（内置控制台 5 个 REST API MockMvc 全链路验收）
