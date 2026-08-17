package com.shortlink.infra.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * 平台自定义指标注册中心（四大核心指标 + 补充指标）。
 *
 * <p>统一在启动时绑定 Gauge/Counter，业务代码只调用 record 方法，不直接接触 MeterRegistry，
 * 保证指标命名规范且无魔法字符串散落。</p>
 *
 * <p>分层说明：本类属于基础设施层（观测数据源），monitor 模块负责观测处理
 * （Gauge 绑定、慢调用处理器、JFR），依赖方向 monitor -> infra 单向无环。</p>
 */
@Component
public class ShortLinkMetrics {

    /** 布隆过滤器命中率（判定"可能存在"的比例） */
    public static final String METRIC_BLOOM_PASS_RATE = "shortlink_bloom_pass_rate";
    /** 布隆过滤器判定次数（Gauge；注意 Prometheus 会去除 Gauge 的 _total 后缀，暴露名为 shortlink_bloom_check） */
    public static final String METRIC_BLOOM_CHECK_TOTAL = "shortlink_bloom_check";
    /** 穿透到 DB 的请求总数 */
    public static final String METRIC_CACHE_PENETRATION_TOTAL = "shortlink_cache_penetration_total";
    /** Redis Stream 消费滞后（XPENDING 数量） */
    public static final String METRIC_STREAM_LAG = "shortlink_stream_lag";
    /** Redis 阻塞客户端数（INFO clients.blocked_clients，持续 >0 说明命令阻塞/连接等待） */
    public static final String METRIC_REDIS_BLOCKED_CLIENTS = "shortlink_redis_blocked_clients";
    /** 限流拒绝总数（Gauge；同上，暴露名为 shortlink_rate_limit_rejected） */
    public static final String METRIC_RATE_LIMIT_REJECTED_TOTAL = "shortlink_rate_limit_rejected";
    /** 点击事件异步队列溢出丢弃总数 */
    public static final String METRIC_CLICK_DROPPED_TOTAL = "shortlink_click_dropped_total";
    /** 点击事件消费失败总数 */
    public static final String METRIC_CLICK_CONSUME_FAILED_TOTAL = "shortlink_click_consume_failed_total";

    private final MeterRegistry registry;
    private final Counter cachePenetration;
    private final Counter clickDropped;
    private final Counter consumeFailed;
    private final AtomicLong bloomCheckTotal = new AtomicLong();
    private final AtomicLong streamLag = new AtomicLong();
    private final AtomicLong redisIdleConnections = new AtomicLong();

    public ShortLinkMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.cachePenetration = Counter.builder(METRIC_CACHE_PENETRATION_TOTAL)
                .description("短链不存在却穿透到 DB 的请求总数（布隆过滤器误判 + 未命中）")
                .register(registry);
        this.clickDropped = Counter.builder(METRIC_CLICK_DROPPED_TOTAL)
                .description("点击事件异步队列满被丢弃的总数")
                .register(registry);
        this.consumeFailed = Counter.builder(METRIC_CLICK_CONSUME_FAILED_TOTAL)
                .description("点击事件消费失败总数")
                .register(registry);
    }

    /** 绑定动态 Gauge（供外部采样源注册，幂等）。使用 Supplier 两参重载，类型安全。 */
    public void bindBloomPassRate(Supplier<Double> supplier) {
        Gauge.builder(METRIC_BLOOM_PASS_RATE, supplier)
                .description("布隆过滤器 contains 判定通过率，低于阈值应告警")
                .register(registry);
    }

    public void bindRateLimitRejected(Supplier<Long> supplier) {
        Gauge.builder(METRIC_RATE_LIMIT_REJECTED_TOTAL, supplier)
                .description("限流拒绝累计次数")
                .register(registry);
    }

    public void bindBloomCheckTotal(Supplier<Long> supplier) {
        Gauge.builder(METRIC_BLOOM_CHECK_TOTAL, supplier)
                .description("布隆过滤器 contains 判定累计次数")
                .register(registry);
    }

    public void bindStreamLag(Supplier<Long> supplier) {
        Gauge.builder(METRIC_STREAM_LAG, supplier)
                .description("click-stream 未消费消息数（XPENDING）")
                .register(registry);
    }

    public void bindRedisBlockedClients(Supplier<Long> supplier) {
        Gauge.builder(METRIC_REDIS_BLOCKED_CLIENTS, supplier)
                .description("Redis 阻塞客户端数（持续 >0 说明命令阻塞/连接等待）")
                .register(registry);
    }

    public void recordCachePenetration() {
        cachePenetration.increment();
    }

    public void recordClickDropped() {
        clickDropped.increment();
    }

    public void recordConsumeFailed() {
        consumeFailed.increment();
    }

    public void setStreamLag(long lag) {
        streamLag.set(lag);
    }

    public void setRedisIdleConnections(long idle) {
        redisIdleConnections.set(idle);
    }

    public long incrementBloomCheck() {
        return bloomCheckTotal.incrementAndGet();
    }
}
