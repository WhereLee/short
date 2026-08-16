package com.shortlink.monitor.observation;

import com.shortlink.infra.config.ShortLinkProperties;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 慢调用观察处理器：@Observed 链路结束时对比 SLO 阈值，超阈值输出 WARN 结构化日志。
 *
 * <p>一次埋点（@Observed）同时产出三份输出：
 * <ol>
 *   <li>Prometheus 直方图（p50/p95/p99，由 Micrometer 默认处理器自动记录，可聚合告警）</li>
 *   <li>结构化慢调用日志（本类，含 traceId，可关联 Zipkin 全链路定位慢在 Redis 还是 MySQL）</li>
 *   <li>分布式追踪 span（Zipkin）</li>
 * </ol></p>
 *
 * <p><b>实现教训（必读）</b>：耗时打点绝不能通过
 * {@code context.addLowCardinalityKeyValue("startNanos", ...)} 实现——
 * low-cardinality key 会进入 @Observed 生成的 Timer 标签，每个请求的纳秒值不同，
 * 导致每个请求注册一个新 Timer 指标（压测 1 分钟注册 66 万个 66 桶直方图，
 * 4GB 堆 OOM）。正确做法：只监听业务观测名（{@code shortlink.*}），
 * 耗时放 ThreadLocal 侧表，与指标标签体系完全隔离。</p>
 */
@Slf4j
@RequiredArgsConstructor
public class SlowCallObservationHandler implements ObservationHandler<Observation.Context> {

    private static final ThreadLocal<Long> START_NANOS = new ThreadLocal<>();

    private final ShortLinkProperties properties;

    @Override
    public boolean supportsContext(Observation.Context context) {
        // 只处理业务观测：避免与 http.server.requests 等框架观测的 onStart/onStop 交错
        // （框架观测与业务观测在同一线程上嵌套，共用 ThreadLocal 会互相覆盖）。
        // 注：supportsContext 在 observation 创建早期即被调用，name 可能尚未设置，需判空
        String name = context.getName();
        return name != null && name.startsWith("shortlink.");
    }

    @Override
    public void onStart(Observation.Context context) {
        START_NANOS.set(System.nanoTime());
    }

    @Override
    public void onStop(Observation.Context context) {
        Long startNanos = START_NANOS.get();
        START_NANOS.remove();
        if (startNanos == null) {
            return;
        }
        long durationMillis = (System.nanoTime() - startNanos) / 1_000_000;
        String name = context.getName();
        long threshold = thresholdFor(name);
        if (durationMillis > threshold) {
            // traceId 由 tracing bridge 注入 MDC，随日志输出可关联 Zipkin
            log.warn("SLOW_CALL name={} durationMs={} thresholdMs={}",
                    name, durationMillis, threshold);
        }
    }

    private long thresholdFor(String observationName) {
        ShortLinkProperties.SlowCall config = properties.getSlowCall();
        if (observationName.contains("create")) {
            return config.getWriteThresholdMs();
        }
        if (observationName.contains("redirect")) {
            return config.getReadThresholdMs();
        }
        return Math.max(config.getReadThresholdMs(), config.getWriteThresholdMs());
    }
}
