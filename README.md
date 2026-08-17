# 高性能短链平台 + 可观测性系统

> 模块化单体 · Spring Boot 3.5 · Redis Streams 异步解耦 · 可观测性三支柱（Metrics/Logs/Traces）
> 硬约束：无 Docker；本地 Redis 5.0.14（Windows）；i5-12500H / 16GB 轻薄本实测

## 一、架构总览

```
                        ┌─────────────────────────────────────────────────┐
                        │                 shortlink-web (8081)            │
                        │  /api/v1/shorten          /{shortCode}          │
                        └──────────┬──────────────────────┬───────────────┘
                                   │                      │
              ┌────────────────────▼─────┐     ┌──────────▼───────────────┐
              │  写链路（shortlink-service）│     │ 读链路（shortlink-service）│
              │ URL校验 → 幂等查重(hash)   │     │ Caffeine L1(热路径零Redis) │
              │ 令牌桶限流(Lua) → 雪花+Base62│     │ → BF防穿透 → Redis L2    │
              │ MySQL落库 → 同步置位BF     │     │ → MySQL L3 → 302重定向    │
              └──────────┬────────────────┘     └──────────┬──────────────┘
                         │                                 │ 点击事件(异步线程池)
                         ▼                                 ▼
                 ┌──────────────┐                ┌──────────────────┐
                 │ MySQL 8.0    │                │ Redis 5.0 Stream │
                 │ t_short_link │                │ click-stream     │
                 │ t_click_event│                └────────┬─────────┘
                 └──────────────┘                         │ XREADGROUP
                                                          ▼
                                         ┌────────────────────────────────┐
                                         │   流式处理（shortlink-stream）   │
                                         │ 批量消费100 → INSERT IGNORE批量  │
                                         │ 环形秒桶(60) → TopK → ZSet       │
                                         │ 死信: XCLAIM + click-stream-dlq │
                                         └────────────────────────────────┘

   可观测性: Micrometer Observation → Prometheus(9090) / Zipkin(9411) / Grafana(3000)
   性能取证: /perf/dump → JFR(.jfr) → JMC / 火焰图
```

## 二、模块划分

| 模块 | 职责 |
|---|---|
| shortlink-common | Result / ErrorCode / BizException / 雪花ID / Base62 / URL与短码校验 |
| shortlink-domain | ShortLink / ClickEvent / UrlBlacklist 实体 |
| shortlink-infra | Redis(Redisson+Lettuce) / MyBatis-Plus / 布隆过滤器 / Lua限流 / 异步线程池 / Stream发送 / 域名黑名单 / 缓存条目 / 数据预置 / 指标注册 |
| shortlink-service | 写链路 ShortLinkService（创建/删除）/ 读链路 RedirectService |
| shortlink-stream | Stream消费者 / 环形秒桶滑动窗口 / TopK发布 |
| shortlink-monitor | Observation慢调用处理器 / 指标绑定 / JFR录制 |
| shortlink-web | 启动类 / Controller / 全局异常（唯一部署模块） |

依赖方向单向无环：`web → {service, stream, monitor} → infra → domain → common`。

## 三、本地环境要求与启动

| 组件 | 版本要求 | 启动方式 |
|---|---|---|
| JDK | 17 LTS | — |
| Maven | 3.9+ | — |
| MySQL | 8.0（3306，root/root） | 系统服务；库 `shortlink` / `shortlink_test` 自动建表：`mysql -uroot -proot shortlink < docs/sql/schema.sql` |
| Redis | 5.0.14+（6379） | Windows 服务（`redis`） |
| Prometheus | 3.x（9090） | `D:\tools\prometheus\prometheus-3.13.2.windows-amd64\prometheus.exe --config.file=prometheus.yml`（配置已复制） |
| Grafana | 13.x（3000） | `D:\tools\grafana\grafana-13.1.3\bin\grafana.exe`（admin/admin），导入 `docs/monitoring/grafana-dashboard.json` |
| Zipkin | 3.x（9411） | `java -Xms256m -Xmx512m -jar c:\Users\lrs\Desktop\py\zipkin\zipkin-server-exec.jar`（内存存储，重启丢历史 span） |
| k6 | 2.x | `D:\tools\k6\k6-v2.2.0-windows-amd64\k6.exe run k6/read-test.js` |

应用启动：

```bash
mvn install -DskipTests
cd shortlink-web && mvn spring-boot:run
```

启动时（dev）自动预置 1 万条短链到 MySQL + 布隆过滤器 + Redis（`shortlink.data-seed.enabled` 可关）。

## 三’、HTTP API 一览

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/v1/shorten` | 创建短链；可选 `expireSeconds`（过期秒数）、`customCode`（4-12 位自定义短码，占用冲突 409） |
| GET | `/{shortCode}` | 302 重定向；不存在/已删除/已过期返回 404 |
| DELETE | `/api/v1/{shortCode}` | 逻辑删除（删后重定向 404，同步驱逐 L1/L2 缓存） |
| GET | `/api/v1/stats/top10` | 当前滑动窗口 Top10 热门短链（流式聚合结果可见化） |
| POST | `/perf/dump/start` `/perf/dump/stop` | JFR 性能取证 |

创建示例（带过期与自定义短码）：

```json
POST /api/v1/shorten
{"originUrl": "https://example.com/sale", "expireSeconds": 3600, "customCode": "myshop"}
```

## 四、关键设计决策（面试重点）

1. **布隆过滤器只防穿透、不去重**：BF 有误判率，判定"一定不存在"可靠、判定"存在"不可靠。去重靠 `url_hash`（MD5）唯一索引实现"同一长链并发创建只生成一条"的幂等。
2. **新短码落库后同步置位 BF**：异步置位会让新短码在窗口期内被读链路误拦截（业务不可用）——常见实现错误。
3. **三级缓存 + 防击穿 + 热路径零 Redis**：Caffeine `get(key, loader)` 自带 singleflight；**BF 后置于 L1**——热数据命中 L1 后完全不碰 Redis（压测实测 Redis 命令数减半，避免单线程 Redis 成为高并发瓶颈）；空值用标记短缓存防穿透风暴。
4. **Lua 令牌桶原子限流**：脚本内"检查+扣减"原子完成，多实例一致；读/写接口独立配额（`shortlink.rate-limit.*`）。
5. **点击日志背压隔离**：重定向主链路与日志写入隔离（有界线程池 + 满丢弃计数），日志绝不拖垮主链路。
6. **环形秒桶（非时间轮）**：滑动窗口用 60 个秒桶 + CAS 抢占重置；HashedWheelTimer 是定时器不是统计器。
7. **幂等消费**：click_id 主键 + INSERT IGNORE 批量，重复消费无脏数据。
8. **Redis 5.0 适配**：无 XAUTOCLAIM → XCLAIM + XPENDING 实现死信重试；无 XINFO lag → XPENDING 计数做 lag 指标。
9. **慢调用检测用 Observation 而非自研 AOP**：@Observed 一次埋点产出三份输出——Prometheus 直方图（p50/p95/p99）、结构化 WARN 日志（带 traceId 可跳 Zipkin）、分布式追踪。
10. **url_hash 去重是产品决策不是必然正确**（`shortlink.dedup-by-url` 可关）：开启省存储但点击统计归属混淆（两用户同链共用一码）、链接无所有权；关闭则每次创建新码（urlHash 掺入 id 避开唯一索引）。行业主流（bit.ly 等）不去重，t.cn 式去重为省存储/CDN。
11. **过期与缓存 TTL 对齐**：带 `expireTime` 的短链在 L1 由 Caffeine `Expiry` 按剩余有效期封顶、L2 以 TTL 封顶，链接过期即从各级缓存消失，无需等自然失效；落库时过期时间对齐整秒（MySQL DATETIME 秒精度，毫秒截断会导致短 TTL 链接提前判过期）。
12. **删除/过期的布隆过滤器语义**：BF 不支持移除置位，逻辑删除后访问会过 BF 再被 DB 的 `is_deleted=0` 条件拦下返回 404——语义正确，仅多一次回源；残留置位由低峰期定时重建清除（临时 key 构建 → RENAME 原子替换，零不可用窗口；`shortlink.bloom-filter.rebuild.*` 可配）。
13. **域名黑名单门禁**：短链是钓鱼链接的温床，生产短链服务必有内容安全扫描；本地实现为内存 Set + 子域名后缀匹配（封主域防换子域绕过），预留接入真实风控的扩展点。
14. **死信保留完整现场**：重试超限的消息先 XCLAIM 取回完整 record，连同原始字段与原流 ID 写入 DLQ 再 ACK，支持事后复盘与重放（只写 origin 标记是常见实现错误）。

## 五、压测（k6，轻薄本实录）

```bash
# 读压测：1000 VU（短码列表从预置数据导出）
mysql -uroot -proot shortlink -N -e "SELECT short_code FROM t_short_link LIMIT 20;" > k6/codes.csv
k6 run k6/read-test.js

# 写压测：300 VU
k6 run k6/write-test.js
```

### ⚠️ Windows 高并发压测必读（本机实测踩坑）

**现象**：压测到中段大量请求报 `dial tcp ... Only one usage of each socket address`（错误 10048）。

**根因**：Windows 默认动态端口池仅 ~15000 个（`netsh int ipv4 show dynamicport tcp` 可见），TIME_WAIT 默认 120 秒。压测连接 churn 高时 TIME_WAIT 堆积 2.5 万+，端口池耗尽，新连接全部失败。

**修复（需管理员 PowerShell）**：

```powershell
netsh int ipv4 set dynamicport tcp start=1025 num=64510   # 端口池扩到 6.4 万
reg add "HKLM\SYSTEM\CurrentControlSet\Services\Tcpip\Parameters" /v TcpTimedWaitDelay /t REG_DWORD /d 30 /f  # TIME_WAIT 缩短到 30s
# 重启后生效
```

**另**：压测与本服务同机时，压测机自身也会消耗端口/CPU，报告数值为"同机压测"口径，应如实标注。

### 压测实测数据（i5-12500H / 16GB 轻薄本，同机压测，k6）

| 场景 | VU | QPS | p95 | 失败率 | 备注 |
|---|---|---|---|---|---|
| 读（Caffeine L1 命中） | 10 | 5,019 | 3ms | 0% | 纯热路径 |
| 读（Caffeine L1 命中） | 500 | 14,351 | 66ms | 0.10% | 无 sleep 全速 |
| 读（Caffeine L1 命中） | 1000 | 14,490 | 109ms | 0.27% | 应用稳定（1GB 堆） |
| 读（限流保护） | 1000 | 8,508 | 594ms | 7.25% | 超 1 万/s 配额触发 429 |
| 写（纯性能） | 10 | 505 | 23.5ms | 0% | 含 MySQL 落库+BF置位+缓存预热 |
| 写（限流保护） | 300 | 3,768 | 286ms | 72% | 配额 1 千/s，429 比例与计算吻合 |

**结论**：读链路热路径 QPS 1.4 万+（受限于本机 k6/Windows 调度，非应用瓶颈）；写链路 p95 23.5ms；限流器在超配额时精确拒绝（429 比例 ≈ 超出比例）。

### 压测报告模板（填入实测值）

| 场景 | VU | 时长 | QPS | p95 | p99 | 错误率 | 备注 |
|---|---|---|---|---|---|---|---|
| 读（命中缓存） | 500 | 60s | ___ | ___ | ___ | ___ | — |
| 读（含缓存穿透） | 500 | 60s | ___ | ___ | ___ | ___ | 10% 不存在短码 |
| 写（含落库） | 150 | 30s | ___ | ___ | ___ | ___ | — |
| 写（限流保护） | 500 | 30s | ___ | ___ | ___ | ___ | 观察 429 比例 |

## 六、可观测性使用手册

- **指标**：`http://localhost:8081/actuator/prometheus`。四大自定义指标：
  - `shortlink_bloom_pass_rate`（Gauge，<95% 告警，带样本量门槛 `shortlink_bloom_check > 1000` 防冷启动误报）
  - `shortlink_cache_penetration_total`（Counter，穿透 DB 次数）
  - `shortlink_stream_lag`（Gauge，XPENDING 未消费数，>1000 告警）
  - `shortlink_redis_blocked_clients`（Gauge，Redis 阻塞客户端数）
  - 补充：`shortlink_rate_limit_rejected` / `shortlink_click_dropped_total` / `shortlink_click_consume_failed_total`
  - ❗命名陷阱：Gauge 型指标的 `_total` 后缀会被 Prometheus registry 去除（如 `shortlink_bloom_check`），告警表达式必须用暴露后的真实名
- **慢调用**：读 >50ms / 写 >20ms（`shortlink.slow-call.*` 可调）输出 WARN 日志 `SLOW_CALL name=... durationMs=...`，日志含 traceId，可在 Zipkin 按 traceId 查完整链路。
- **告警**：Prometheus `rules.yml`（BF 通过率、lag、p99 三条规则），Alertmanager 可选。
- **性能取证**：`POST /perf/dump/start?duration=30` → 压测复现 → `POST /perf/dump/stop` → 返回 .jfr 路径（D:\tools\jfr），用 JDK Mission Control 或转火焰图分析热点。
- **Grafana**：导入 `docs/monitoring/grafana-dashboard.json`（QPS、p50/p95/p99、BF 通过率、lag、穿透率、限流面板）。

## 七、开发规范

- 单测：`mvn test`（雪花/Base62/URL/短码/缓存条目/环形桶 60 用例）
- 配置零硬编码：全部走 `shortlink.*`（ShortLinkProperties）
- 日志：dev 彩色可读 / prod JSON 结构化（logback-spring.xml）
- 提交规范：Conventional Commits（feat/fix/docs/refactor/test）

## 八、开发期踩坑记录（真实排查过程，面试可讲）

| # | 现象 | 根因 | 修复 |
|---|---|---|---|
| 1 | Base62 编码雪花 ID 抛"负数"异常 | 雪花 ID 最高位为符号位，Java long 为负 | 按无符号 64 位语义编码（Long.divideUnsigned） |
| 2 | Lua 限流 `tonumber(ARGV[2])` 为 nil | Redisson 3.29+ 默认 Kryo5 codec，eval 参数被二进制序列化 | eval 显式 StringCodec + 参数转 String |
| 3 | Redisson eval `ReturnType.INTEGER` ClassCastException | 单值 Lua 返回与 INTEGER 期望不符 | 改用 ReturnType.VALUE + Number 判断 |
| 4 | XADD 报 "Invalid stream ID" | Redisson 3.52 链式 XADD 生成 KEEPREF（面向 Redis 6.2+），本地 5.0 不支持 | 改用 Lettuce（StringRedisTemplate + 定期 XTRIM MAXLEN ~） |
| 5 | MyBatis-Plus 分页插件类找不到 | 3.5.9+ 拆到 mybatis-plus-jsqlparser 模块 | 补依赖 |
| 6 | HikariCP 加载驱动失败 | infra 漏配 mysql-connector-j | 补 runtime 依赖 |
| 7 | Micrometer Gauge 全 NaN | 1.15 三参 builder 传 Supplier 的泛型错配 | 用两参 `builder(name, Supplier<Number>)` 重载 |
| 8 | TimerObservationContext 不存在 | Micrometer 1.13+ 移除该 API | 用 Context + onStart/onStop 打点自算耗时 |
| 9 | JFR dump 报 I/O 错误且产出 0 字节文件 | JDK 17 Windows 上 setToDisk(false)+dump() 的 bug（最小复现验证） | 磁盘模式 + setDestination()，stop 后自动落盘 |
| 10 | 压测中段端口耗尽（错误 10048） | Windows 动态端口池 ~1.5 万 + TIME_WAIT 120s，连接 churn 堆积 | 见"Windows 高并发压测必读" |
| 11 | k6 读压测 100% 失败 | 上一条导致的 TIME_WAIT 堆积 2.5 万+ | 等消退 + 端口池调优 + VU 规模现实化 |
| 12 | 1000 VU 压测把应用打 OOM（4GB 堆） | 慢调用处理器把 `startNanos` 写进 Observation low-cardinality key → 进入 Timer 标签 → 每个请求注册一个新 66 桶直方图指标，1 分钟 66 万个指标 | 耗时改 ThreadLocal 侧表打点，与指标标签隔离；supportsContext 只匹配业务观测名；JVM 显式 -Xmx1g |
| 13 | 压测把 Redis 5.0 Windows 服务打崩、数据全丢 | 每秒 1.2 万+ 命令（BF contains + XADD + 消费轮询）超出移植版承受力；崩溃时 RDB 未及快照 | BF 后置于 Caffeine（热路径零 Redis 依赖，Redis 命令数减半）；BF 启动自愈重建（tryInit 检测数据丢失，从 MySQL 全量重建；实测 12 万条约 16.1s，期间读链路回源不中断） |
| 14 | BF pass_rate 告警冷启动误报 | contains/total 比值在低样本期剧烈抖动，0.95 阈值无样本量保护 | 告警规则加门槛：`shortlink_bloom_pass_rate < 0.95 and shortlink_bloom_check > 1000` |
| 15 | `shortlink_bloom_check_total` 在 Prometheus 端点查不到 | **Gauge 型指标的 `_total` 后缀会被 Prometheus registry 剥离**（只有 Counter 保留） | 指标常量改为 `shortlink_bloom_check` / `shortlink_rate_limit_rejected`，告警表达式同步 |
| 16 | 过期链接"创建后立即 404" | MySQL DATETIME 秒精度截断毫秒，落库 expire_time 可能早于预期（毫秒部分被砍） | 计算过期时间统一 `.withNano(0)` 对齐整秒 |
| 17 | BF 定时重建首版"秒完成"且 RENAME 报 no such key | **雪花 id 非单调递增**（含负值），`gt(id, 0)` 的 keyset 分页排除了全部负 id 行→空重建；临时 key 也从未写入 | keyset 分页改 OFFSET 分页；重建窗口补置位改按 `createTime >= 快照时刻` 而非 `id > 快照 id` |

## 九、数据集生成

```bash
# 10 万条模拟点击日志（热点短码 80/20 长尾分布）
python tools/data-generator.py --count 100000 --output click_logs.csv
# 只生成短码列表
python tools/data-generator.py --count 10000 --output seed_codes.csv --codes-only
```
