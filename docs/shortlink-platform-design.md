# 高性能短链平台 + 可观测性系统 — 设计定稿 v1.0

> 状态：设计已定稿，待用户最终确认后进入编码
> 定位：毕业生求职简历项目 —— 摆脱学生开发思维，按工业化/技术化标准交付
> 硬约束：**无 Docker**、本地轻薄本（i5-12500H / 16GB）、Redis 不升级（维持 5.0.14）、不用 MQ（本机有 RocketMQ 5.3.1 但先不用）

---

## 1. 项目核心目标

构建集 **读高并发（三级缓存）**、**写高并发（分布式限流）**、**异步解耦（Redis Streams）**、**流式聚合（滑动窗口 TopK）** 于一体的短链接平台；内置媲美若依但深度超越的 **可观测性系统（Metrics / Logs / Traces 三支柱）**，实现压测下的自动瓶颈诊断。

## 2. 环境盘点（2025-08 实测）

| 组件 | 现状 | 结论 |
|---|---|---|
| JDK / Maven | 17.0.10 LTS / Maven 3.9.9 | 可用 |
| MySQL | 8.0.44，服务运行中 (3306)，slow_query_log 已开启（long_query_time=10s） | 可用，方案内含调优建议（不强制改全局配置） |
| Redis | **5.0.14.1 Windows 移植版** (6379)，服务运行中 | 维持不升级（讨论结论见 §7） |
| PostgreSQL | 18.3 运行中 (5432) | 本项目用不上 |
| RocketMQ | D:\rocketmq-5.3.1（解压版，未运行） | 不用，方案走 Redis Streams |
| Prometheus / Grafana / Zipkin / k6 | 均未安装 | 需下载（解压即用，合计 ~350MB） |
| 硬件 | i5-12500H（12 核 16 线程）+ 16GB 内存 | 压测可行，参数按此设计 |
| .m2 依赖缓存 | Spring Boot 3.2~3.5、Redisson 3.52.0、Caffeine、micrometer-prometheus | 依赖下载快 |

## 3. 原方案评审（对 AI 设计文档的修正）

### 3.1 认同保留
- 短链核心链路（雪花 + Base62 + 布隆过滤器 + 三级缓存 + 302 重定向）是行业标准组合
- 无 Docker 约束下用 **Redis Streams 替代 RocketMQ** 是正确决策（面试可讲 XADD / XREADGROUP / ACK / XCLAIM 机制）
- 四大自定义指标方向正确

### 3.2 必须修正的点
1. **"简单 AOP + Redis ZSet 存慢日志"太学生** → 升级为 **Micrometer Observation API**（`@Observed`）：一份埋点，同时产出 Prometheus 直方图（p50/p95/p99）+ 结构化 JSON 日志（含 traceId）+ Zipkin 全链路追踪。慢调用定位闭环：日志 traceId → Grafana → Zipkin 链路。
2. **布隆过滤器概念错误**：原文档"用 BF 去重"是错的（BF 有误判率，只能判"一定不存在"）。正确分工：
   - 写链路去重：MySQL 唯一索引（URL 查重 + 短码唯一约束）
   - 读链路防穿透：BF 拦截不存在的短码
   - **新短码写入后同步置位**（纠正原文档"异步更新"bug —— 异步置位会让新短码在窗口期内被自己的 BF 误拦截）
3. **"时间轮"与"滑动窗口"混淆**：HashedWheelTimer 是定时器不是统计器。滑动窗口用**环形秒桶**（60 个秒桶 + AtomicLong 计数，纯内存 O(1)，参考 Hystrix 实现），快照调度用 `@Scheduled`。
4. **测试缺失**（原文档完全没提）→ 单元测试（雪花/Base62/令牌桶 Lua/环形桶）+ 集成测试（test profile 连本地 Redis/MySQL，独立库/db index）。
5. **硬编码**：1000 QPS、50ms/20ms 阈值、预置数据量 → 全部 `@ConfigurationProperties` 配置化 + profile 区分（dev 预置、prod 不预置）。
6. **失败处理缺失** → 限流 429 降级、Caffeine `get(key, loader)` 防击穿、消费失败重试 + 死信（XCLAIM）、点击事件背压丢弃计数。
7. **JMeter 对接 Prometheus 的坑**：官方无 Backend Listener 直连 Prometheus（需第三方插件）→ 改用 **k6**（单 exe、原生 Prometheus remote write、轻薄本友好）。
8. **Arthas 自动 attach 是坏味道**（运维逻辑进业务 main）→ 改用 **JFR**（JDK 17 自带 FlightRecorder API，start/dump，零依赖，Windows 完美支持，可转火焰图）；Arthas 仅写入 README 手动教程。

## 4. 技术选型定稿

| 项 | 选型 | 理由 |
|---|---|---|
| 框架 | Spring Boot **3.5.16** | .m2 已缓存；Redisson 3.52 兼容 |
| 缓存 | Redisson 3.52 + Caffeine | 布隆过滤器、分布式锁、Stream 客户端 + 本地 L1 缓存 |
| 观测 | Micrometer + micrometer-registry-prometheus + micrometer-tracing + Zipkin | 三支柱 |
| ORM | MyBatis-Plus（待用户确认） | 国内面试认知度高、批量插入支持好 |
| 压测 | k6（单 exe ~30MB） | 原生 Prometheus 对接、轻薄本 1000+ VU 无压力 |
| 测试 | JUnit5 + AssertJ + Mockito | 标准组合 |
| 监控栈 | Prometheus + Grafana（解压即用、按需启停） | 不注册服务 |
| 追踪 | Zipkin（`java -Xmx512m -jar`） | 轻量 |
| 数据库 | MySQL 8.0.44（已有） | — |

## 5. 模块与类清单

```
shortlink-common    工具与公共：Result / ErrorCode / BizException / SnowflakeIdGenerator / Base62
shortlink-domain    领域模型：ShortLink / ClickEvent（实体与枚举）
shortlink-infra     基础设施：RedisConfig / BloomFilterService(Redisson RBF) / LuaRateLimiter(令牌桶)
                    StreamProducer(XADD) / ClickEventAsyncService(@Async 线程池)
shortlink-service   业务：ShortLinkService(写链路) / RedirectService(读链路)
shortlink-stream    流式：StreamConsumer(批量消费+批量入库) / SlidingWindowRingBuffer(环形秒桶)
                    TopKPublisher(每分钟 Top10 → Redis ZSet)
shortlink-web       HTTP 层：ShortLinkController / RedirectController / PerfDumpController / 全局异常
shortlink-monitor   观测：ObservationConfig / ShortLinkMetrics(自定义指标) / SlowCallHandler
```

## 6. 关键设计决策

### 6.1 写链路（/api/shorten）
1. 参数校验（jakarta validation）→ MySQL 唯一索引查重/兜底
2. 雪花算法生成 ID → Base62 编码为短码
3. **分布式令牌桶限流**（Redis + Lua，写/读独立配额，配置化）→ 超限返回 429 + 计数指标
4. MySQL 写入（短码唯一约束）→ 成功后 **同步置位 BF** → 写 Caffeine + Redis 缓存
5. 记录 `shortlink_created_total` 等指标

### 6.2 读链路（/{shortCode}）
1. BF 拦截不存在短码（命中率指标 `shortlink_bloom_hit_rate`）
2. Caffeine（1 分钟）→ Redis（TTL 配置化）→ MySQL（穿透计数 `shortlink_cache_penetration_total`）
3. Caffeine `get(key, loader)` 天然防击穿；Redis 层 Redisson Lock 防击穿（可选，按压测数据决定）
4. 302 重定向（ResponseEntity 302 + Location）
5. 点击事件异步入 Stream（click-stream），主线程立即返回

### 6.3 异步解耦（点击日志）
- @Async 独立线程池：core 4 / max 8 / 有界队列 10000，**溢出丢弃 + 计数**（防背压拖垮重定向链路）
- 事件体：clickId(雪花) / shortCode / ip / userAgent / ts

### 6.4 流式聚合（Top10）
- StreamConsumer ×2：批量拉取 100 条 → **批量插入 MySQL**（batch 100 + `rewriteBatchedStatements=true`）→ ACK
- 消费幂等：clickId 唯一索引兜底
- **环形秒桶**：60 秒桶 + AtomicLong，事件到达 O(1) 更新（如 `bucket[ts%60].increment(code)`），异步线程池写桶（不阻塞消费线程）
- 每分钟快照：聚合 60 桶 → Top10 → ZSet（`shortlink:top10:minute`）
- 死信：消费失败重试 N 次 → XCLAIM 转 pending → 超时进 `click-stream-dlq`（Redis 5.0 无 XAUTOCLAIM，用 XCLAIM + XPENDING）

### 6.5 可观测性（核心卖点）
- **埋点**：读链路/写链路/消费链路 `@Observed` → Timer（p50/p95/p99）+ 结构化日志
- **四指标**（适配 Redis 5.0）：
  - `shortlink_bloom_hit_rate`：Gauge，BF 命中/查询
  - `shortlink_cache_penetration_total`：Counter，穿透到 DB 次数
  - `shortlink_stream_lag`：Gauge，**XPENDING 计数**（5.0 无 XINFO lag）
  - `shortlink_redis_wait_seconds`：Histogram，Redisson 自带 Micrometer metrics
- **慢调用**：阈值配置化（读 >50ms / 写 >20ms），超阈值输出 WARN 结构化日志（JSON + traceId），Prometheus 告警
- **/perf/dump**：JFR start/dump（.jfr → JMC / 火焰图），CPU 飙升时一键取证
- **Grafana dashboard.json** + **Prometheus rules.yml**（BF<95% / lag 增长 / p99 超阈值）

## 7. Redis 版本讨论结论（5.0.14 维持）

**Windows 上 Redis 7.x 的现实**：
- Redis 官方不支持 Windows；tporadowski 移植版停在 5.0.14，7.x 无官方免费直装
- 7.x 的 Windows 途径：Memurai（Developer 免费但需注册邮箱拿 license key，商业收费）、社区构建（redis-windows，稳定性无保证）、WSL（需启用子系统）
- 用户观察正确：**5.x 和 7.x 在 Windows 上安装方式确实不同，7.x 存在收费/注册门槛**

**结论：维持 5.0.14，不升级、不装 Docker、不碰 WSL。**
5.0 完整支持 Streams 核心（XADD / XREADGROUP / XACK / XCLAIM / XPENDING），方案已做适配：
- 死信：XCLAIM（6.2 的 XAUTOCLAIM 不可用）
- lag 指标：XPENDING 计数自算（7.0 的 XINFO lag 不可用）

## 8. 轻薄本参数定稿（i5-12500H / 16GB）

- JVM：`-Xms512m -Xmx1g`，G1
- 点击事件线程池：core 4 / max 8 / 队列 10000
- Stream 消费者：2 个
- 压测规模现实化：k6 写 300 VU / 读 1000 VU，目标读 3~5k QPS / 写 1~2k QPS
- README 如实记录轻薄本实测，不吹 10 万 QPS
- 内存预算：MySQL+Redis 常驻 ~800MB；压测时 Prometheus+Zipkin+应用+k6 ~2.5GB

## 9. 下载清单（性价比评估，~350MB 全部解压即用）

| 工具 | 大小 | 必要性 | 说明 |
|---|---|---|---|
| k6 | ~30MB 单 exe | 必要 | 替代 JMeter（JMeter 2000 并发在轻薄本先 OOM 自己） |
| Prometheus | ~100MB | 必要 | 指标采集，项目核心卖点 |
| Grafana | ~150MB | 必要 | 可视化，按需启动 |
| Zipkin | ~60MB jar | 推荐 | 全链路追踪 |

## 10. 阶段计划（每阶段独立验证）

- Phase 1 基础骨架：多模块 pom、application.yml（dev/test profile）、统一响应/异常、日志 JSON
- Phase 2 写链路：雪花 + Base62 + BF + Lua 令牌桶 + MySQL 写入 + 单测
- Phase 3 读链路：三级缓存 + 302 + 点击事件异步入 Stream + 单测
- Phase 4 流式：Stream 消费者 + 批量入库 + 环形秒桶 TopK + 死信 + 集成测试
- Phase 5 可观测性：@Observed 埋点 + 四指标 + Prometheus + Grafana dashboard + Zipkin + JFR
- Phase 6 交付：k6 压测脚本 + 压测报告 + data-generator.py + README + Git 规范提交

## 11. 待确认事项

- [ ] ORM：MyBatis-Plus（推荐）还是 JPA？
- [ ] 压测工具 k6 确认
- [ ] 工具下载到 D:\tools\ 确认
- [ ] 项目位置：C:\Users\lrs\Desktop\py\shortlink-platform；本地 git init（不推送 GitHub）
