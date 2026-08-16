package com.shortlink.infra.stream;

import com.shortlink.domain.entity.ClickEvent;
import com.shortlink.infra.config.AsyncPoolConfig;
import com.shortlink.infra.redis.RedisKeys;
import com.shortlink.infra.metrics.ShortLinkMetrics;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 点击事件异步发送器：主线程调用后立即返回，事件经有界线程池写入 Redis Stream。
 *
 * <p>Stream 用 {@code MAXLEN ~} 近似裁剪（默认保留 100k 条），防止消费者故障时
 * 消息无限积压撑爆 Redis 内存——积压代价由 {@code shortlink_stream_lag} 指标告警兜底。</p>
 *
 * <p>实现说明：XADD 走 Spring Data Redis（Lettuce）而非 Redisson——
 * Redisson 3.52 的 XADD 链式 API 会生成 KEEPREF 参数（面向 Redis 6.2+），
 * 本地 Redis 5.0 报 "Invalid stream ID"，Lettuce 的 {@code withApproximateTrimming}
 * 生成的 MAXLEN ~ 在 5.0 完全兼容。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ClickEventAsyncService {

    private static final int MAX_STREAM_LENGTH = 100_000;

    private final StringRedisTemplate stringRedisTemplate;
    private final ShortLinkMetrics metrics;

    /** 每 N 次写入执行一次近似裁剪（XTRIM MAXLEN ~），避免每次 XADD 精确修剪的 O(N) 开销 */
    private static final int TRIM_INTERVAL = 1000;
    private final AtomicLong addCounter = new AtomicLong();

    @Async(AsyncPoolConfig.CLICK_EXECUTOR)
    public CompletableFuture<Boolean> send(ClickEvent event) {
        try {
            Map<String, String> body = new HashMap<>();
            body.put("clickId", String.valueOf(event.getClickId()));
            body.put("shortCode", event.getShortCode());
            body.put("ip", event.getIp() == null ? "" : event.getIp());
            body.put("userAgent", event.getUserAgent() == null ? "" : event.getUserAgent());
            body.put("clickTime", event.getClickTime().toString());
            stringRedisTemplate.opsForStream().add(
                    StreamRecords.newRecord()
                            .ofMap(body)
                            .withStreamKey(RedisKeys.CLICK_STREAM));
            if (addCounter.incrementAndGet() % TRIM_INTERVAL == 0) {
                stringRedisTemplate.opsForStream().trim(RedisKeys.CLICK_STREAM, MAX_STREAM_LENGTH, true);
            }
            return CompletableFuture.completedFuture(true);
        } catch (Exception e) {
            // 事件丢失可接受（非关键路径），但必须可观测
            metrics.recordConsumeFailed();
            log.warn("failed to send click event to stream, clickId={}, reason={}",
                    event.getClickId(), e.getMessage());
            return CompletableFuture.completedFuture(false);
        }
    }
}
