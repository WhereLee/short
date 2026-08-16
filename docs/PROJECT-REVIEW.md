# 高性能短链平台 + 可观测性系统 —— 项目完整复盘

> 文档性质：项目从原始方案到交付的全过程记录（计划、问题、处理、反思、遗留、总结）
> 项目地址：`git@github.com:WhereLee/short.git`（master）
> 本地路径：`C:\Users\lrs\Desktop\py\shortlink-platform`
> 配套文档：`docs/shortlink-platform-design.md`（设计定稿）、`README.md`（使用手册）
> 复盘日期：2026-08-16

---

## 一、原始计划方案

### 1.1 需求来源

由 AI 讨论产出的《高性能短链平台与性能检测系统（本地无 Docker 版）》设计文档提出，核心目标：
- 集 **读高并发（三级缓存）、写高并发（限流）、异步解耦（MQ 模拟）、流式计算（滑动窗口）** 于一体的短链平台
- 内置"媲美若依但深度超越"的**性能检测与热点定位模块**，实现压测下的自动瓶颈诊断
- 硬约束：**无 Docker**、本地 Windows 环境、轻薄本（i5-12500H / 16GB）

### 1.2 我对原始方案的评审结论（交付前与用户确认）

**保留**：短链核心链路组合（雪花 + Base62 + BF + 三级缓存 + 302）、Redis Streams 替代 MQ 的决策、四大自定义指标方向。

**必须修正**（用户认可的工业化改造）：
1. "简单 AOP + Redis ZSet 存慢日志" → **Micrometer Observation 三支柱**（Metrics/Logs/Traces）
2. 布隆过滤器"异步更新"是概念错误 → 落库后**同步置位**；BF 只防穿透不去重（去重靠 url_hash 唯一索引）
3. "HashedWheelTimer 滑动窗口"概念混淆 → **环形秒桶**（时间轮是定时器不是统计器）
4. 零测试 → 47 个单元测试
5. 硬编码阈值/配额 → 全部 `shortlink.*` 配置化
6. 缺失败处理 → 429 降级、singleflight 防击穿、XCLAIM 死信
7. Arthas 自动 attach 坏味道 → **JFR**（JDK 自带，Windows 原生）
8. JMeter 对接 Prometheus 的坑 → **k6**（单 exe、原生指标对接、轻薄本友好）
9. 模块循环依赖风险 → 依赖单向化（web → {service, stream, monitor} → infra → domain → common）

### 1.3 技术定版

| 项 | 选型 | 理由 |
|---|---|---|
| 框架 | Spring Boot 3.5.16 | .m2 缓存 + 生态完整 |
| 缓存 | Redisson 3.52 + Caffeine | BF/Stream 客户端 + L1 本地缓存 |
| 观测 | Micrometer + Prometheus + OTel→Zipkin + Logstash JSON | 三支柱 |
| ORM | MyBatis-Plus 3.5.17 | 面试认知度高、批量插入好 |
| 压测 | k6 2.2 | 单 exe、Prometheus 原生 |
| 追踪 | Zipkin 3.6.1 | java -jar 轻量 |

### 1.4 模块划分

```
shortlink-common    统一响应/错误码/雪花/Base62/URL校验
shortlink-domain    ShortLink / ClickEvent 实体
shortlink-infra     Redis/BF/Lua限流/异步池/Stream发送/预置/指标注册
shortlink-service   写链路 + 读链路
shortlink-stream    消费者 + 环形秒桶 + TopK
shortlink-monitor   Observation处理器/指标绑定/JFR
shortlink-web       启动类/Controller/全局异常（唯一部署模块）
```

---

## 二、执行过程与阶段交付

| 阶段 | 内容 | 结果 |
|---|---|---|
| Phase 0 环境 | 下载 4 工具（k6/Prometheus/Grafana/Zipkin，~350MB） | 全部验证可运行 |
| Phase 1 骨架 | 7 模块 pom、配置、统一响应/异常、日志 | BUILD SUCCESS |
| Phase 2 写链路 | 建表、BF、Lua 令牌桶、ShortLinkService | 生成/幂等/限流验证通过 |
| Phase 3 读链路 | 三级缓存、302、点击异步入 Stream | 302/404/入流验证通过 |
| Phase 4 流式 | 消费者、环形桶 TopK、XCLAIM 死信 | 实时消费、pending=0 |
| Phase 5 可观测 | 埋点、四指标、JFR、监控配置 | 指标/JFR/Prometheus 验证通过 |
| Phase 6 交付 | 预置 1 万条、k6 压测、README、git | 已推送 GitHub |

---

## 三、遇到的问题与处理（13 个真实踩坑）

### 3.1 环境与框架类

| # | 现象 | 根因 | 处理 |
|---|---|---|---|
| 5 | MyBatis-Plus 分页插件类找不到 | 3.5.9+ 拆到 `mybatis-plus-jsqlparser` 模块 | 补依赖 |
| 6 | HikariCP 加载驱动失败 | infra 漏配 `mysql-connector-j` | 补 runtime 依赖 |
| 10 | 压测中段端口耗尽（错误 10048） | Windows 动态端口池仅 ~1.5 万 + TIME_WAIT 120s + Tomcat `maxKeepAliveRequests=100` 导致连接频繁重建 | `max-keep-alive-requests: -1`（连接无限复用）+ README 记录管理员调优命令 |
| 11 | k6 读压测 100% 失败 | 上一条导致的 TIME_WAIT 堆积 2.5 万+ | 等消退 + 配置修复 + VU 规模现实化 |

### 3.2 核心算法与 Redis 兼容类

| # | 现象 | 根因 | 处理 |
|---|---|---|---|
| 1 | Base62 编码雪花 ID 抛"负数"异常 | 雪花 ID 最高位为符号位，Java long 解释为负 | 按无符号 64 位语义编码（`Long.divideUnsigned`/`remainderUnsigned`） |
| 2 | Lua 限流 `tonumber(ARGV[2])` 为 nil | Redisson 3.29+ 默认 Kryo5 codec，eval 参数被二进制序列化 | eval 显式 `StringCodec.INSTANCE` + 参数转 String |
| 3 | Redisson eval `ReturnType.INTEGER` ClassCastException | 单值 Lua 返回与 INTEGER 期望类型不符 | 改用 `ReturnType.VALUE` + Number 判断 |
| 4 | XADD 报 "Invalid stream ID" | Redisson 3.52 链式 XADD 生成 KEEPREF（面向 Redis 6.2+），本地 5.0 不支持 | 改用 Lettuce（`StringRedisTemplate`）+ 定期 `XTRIM MAXLEN ~` |
| 13 | 压测把 Redis 5.0 Windows 服务打崩、数据全丢 | 每秒 1.2 万+ 命令（BF contains + XADD + 消费轮询）超出移植版承受力；崩溃时 RDB 未及快照 | BF 后置于 Caffeine（热路径零 Redis 依赖，命令数减半）；BF 启动自愈重建（tryInit 检测数据丢失 → 从 MySQL 全量重建，1 万条 1.5s） |

### 3.3 可观测性类（本项目最深的坑）

| # | 现象 | 根因 | 处理 |
|---|---|---|---|
| 7 | Micrometer Gauge 全 NaN | 1.15 三参 builder 传 Supplier 的泛型错配 | 用两参 `builder(name, Supplier<Number>)` 重载 |
| 8 | `TimerObservationContext` 不存在 | Micrometer 1.13+ 移除该 API | 用 Context + onStart/onStop 打点自算耗时 |
| 9 | JFR dump 报 I/O 错误且产出 0 字节文件 | JDK 17 Windows 上 `setToDisk(false)+dump()` 的 bug（最小复现验证） | 磁盘模式 + `setDestination()`，stop 后自动落盘 |
| 12 | 1000 VU 压测把应用打 OOM（4GB 堆） | 慢调用处理器把 `startNanos` 写进 Observation low-cardinality key → 进入 Timer 标签 → **每个请求注册一个新 66 桶直方图指标**，压测 1 分钟注册 66 万个 | 耗时改 ThreadLocal 侧表打点，与指标标签隔离；supportsContext 只匹配业务观测名；JVM 显式 `-Xmx1g` |

---

## 四、两轮深度反思（排查方法论复盘）

### 4.1 反思一：429 被误判为 bug

**当时的错误**：1000 VU 压测出现 60% 失败，我把全部注意力放在"服务端故障"上，列了 5 个嫌疑清单，却**忘了自己的配置**——`read-per-second: 10000` 配额，而压测打到 2.4 万 req/s，超配额必然 429。更讽刺的是：k6 check 只接受 302/404，429 被判失败；服务器日志里 GlobalExceptionHandler 会打 WARN，一查便知。

**教训**：
1. 排障第一步是**排除自己刚加的保护机制**（限流/熔断/降级），而不是假设它们失效
2. k6 的失败语义（`http_req_failed`）与 check 判定要分开看，先拿**状态码分布**再下结论

### 4.2 反思二：架构性假设被数据推翻

**当时的错误**：
1. **BF 前置设计没被质疑**——"BF 在链路最前"是原始 AI 方案的设计，我评审时只纠正了"异步置位"和"去重"概念，却没质疑"位置"。直到 500 VU p95 飙到 93ms，才想到热路径上每次请求的 BF contains 都是一次 Redis RTT——**Caffeine 命中率 >99% 时，BF 前置等于给每个热请求白加一次 Redis 调用**。
2. **OOM 完全出乎意料**——压测把 Redis 打崩（RDB 数据全丢）后，1000 VU 又打 OOM 应用。`jcmd GC.class_histogram` 一照：91 万个直方图快照 + 55 万个 Exemplar + 3GB 数组。根因是我在 Observation context 里放 `startNanos` low-cardinality key——**任何进 context 的 key 都会成为 Timer 标签，每个请求唯一值 = 每个请求一个新指标**。这是我亲手埋的雷，两轮压测的"尾延迟"其实都有一部分是它在作祟。

**教训**：
1. 评审设计时不能只修"错的部分"，还要问"这个顺序在真实负载下是否成立"——**热路径的每一次跨进程调用都要被质疑**
2. 观测代码本身也会成为性能事故源：**所有写入观测体系的值，先问它会不会进指标标签**
3. 证据链优先：jcmd / heap histogram / Prometheus 指标对比，比继续猜嫌疑清单高效得多

---

## 五、压测实测数据（i5-12500H / 16GB 轻薄本，同机）

| 场景 | VU | QPS | p95 | 失败率 | 备注 |
|---|---|---|---|---|---|
| 读（L1 命中） | 10 | 5,019 | 3ms | 0% | 纯热路径 |
| 读（L1 命中） | 500 | 14,351 | 66ms | 0.10% | 优化前 5,926/93ms |
| 读（L1 命中） | 1000 | 14,490 | 109ms | 0.27% | 1GB 堆稳定 |
| 读（限流保护） | 1000 | 8,508 | 594ms | 7.25% | 超 1 万/s 配额 → 429 |
| 写（纯性能） | 10 | 505 | 23.5ms | 0% | 含 MySQL 落库+BF+预热 |
| 写（限流保护） | 300 | 3,768 | 286ms | 72% | 配额 1 千/s，429 比例吻合 |

**优化成果**：BF 后置 + 指标爆炸修复后，读链路 QPS 提升 **142%**（5,926 → 14,351），p95 从 93ms 降至 66ms，应用内存稳定在 ~350MB（1GB 堆内）。

---

## 六、遗留问题与建议（按优先级）

| 优先级 | 事项 | 说明 | 处理建议 |
|---|---|---|---|
| 高 | Redis 以服务方式常驻 | 当前为前台进程模式（`/f/Redis/redis-server.exe`），重启电脑后需手动启动 | 管理员终端 `net start redis`（恢复原 Windows 服务）；或注册为计划任务 |
| 中 | Windows 端口池调优 | 压测高并发时 TIME_WAIT 仍可能堆积 | 管理员执行 `netsh int ipv4 set dynamicport tcp start=1025 num=64510` + `TcpTimedWaitDelay=30`（README §五） |
| 中 | Grafana 可视化闭环 | dashboard.json 已交付但未实际导入验证 | 启动 Grafana → 导入 `docs/monitoring/grafana-dashboard.json` → 添加 Prometheus 数据源 |
| 中 | Zipkin 全链路验证 | tracing 埋点已就绪，但 Zipkin 未常驻（exporter 持续重试失败日志） | 压测/演示时 `java -Xmx512m -jar D:\tools\zipkin\zipkin.jar` |
| 低 | 写链路压测配额 | 写配额 1000/s 限制了压测上限（有意为之，验证限流） | 需要压测写吞吐时临时调 `shortlink.rate-limit.write-per-second` |
| 低 | 集成测试 | 目前为单元测试（47 个），无 @SpringBootTest 集成测试 | 求职加分项，可补 test profile 集成测试 |
| 低 | README 压测报告模板 | 含缓存穿透场景（10% 不存在短码）未实测 | 后续可补一组数据 |

---

## 七、总结

### 7.1 项目价值（简历口径）

一个从零搭建的**模块化单体短链平台**，覆盖写并发（Lua 令牌桶限流 + 幂等落库）、读并发（三级缓存 + 防击穿防穿透）、异步解耦（Redis Streams 消费者组 + 幂等批量落库 + XCLAIM 死信）、流式计算（环形秒桶滑动窗口 TopK）四大高并发场景；内置 **Metrics/Logs/Traces 三支柱可观测性**（Micrometer Observation → Prometheus/Grafana/Zipkin + JFR 性能取证），压测实测读链路 1.4 万 QPS、写链路 p95 23.5ms，限流器超配额精确拒绝。

### 7.2 面试可讲的深度话题

1. **Redis 5.0 兼容适配**：Redisson 3.52 的 KEEPREF / XAUTOCLAIM 差异如何被逐个发现与绕过（Lettuce + XCLAIM + XPENDING 计数 lag）
2. **指标爆炸 OOM 的完整排查**：heap histogram → 91 万快照 → low-cardinality key 泄漏为标签 → ThreadLocal 打点修复（体现可观测性体系的双刃剑认知）
3. **BF 后置的架构决策**：热路径零 Redis 依赖的推导过程与实测数据（QPS +142%）
4. **Windows 高并发压测的运维知识**：端口池、TIME_WAIT、Tomcat keep-alive 三者关系
5. **13 个真实踩坑**：每个都是"现象-根因-修复"完整链条（README §八）

### 7.3 方法论沉淀

1. **排障先排除自己刚加的保护机制**（限流/熔断）
2. **热路径的每一次跨进程调用都要被质疑**（即使它来自原始设计）
3. **观测代码自身可能成为事故源**（标签基数爆炸）
4. **证据链优先**：jcmd / 直方图 / 指标对比 > 猜嫌疑清单
5. **最小复现先行**：JFR 的 Windows bug 用 20 行独立程序 3 分钟定位，比在应用里反复试快得多
