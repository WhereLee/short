package com.shortlink.stream.consumer;

import com.shortlink.domain.entity.ClickEvent;
import com.shortlink.infra.config.ShortLinkProperties;
import com.shortlink.infra.mapper.ClickEventMapper;
import com.shortlink.infra.redis.RedisKeys;
import com.shortlink.infra.metrics.ShortLinkMetrics;
import com.shortlink.stream.window.SlidingWindowRingBuffer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.connection.RedisStreamCommands.XClaimOptions;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.PendingMessagesSummary;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.domain.Range;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * click-stream 消费者（XREADGROUP 批量消费 + 幂等落库 + 死信）。
 *
 * <p>链路：
 * <ol>
 *   <li>批量拉取（默认 100 条/批，阻塞 2s）</li>
 *   <li>解析为 {@link ClickEvent}，批量 {@code INSERT IGNORE} 落库（click_id 主键幂等）</li>
 *   <li>更新环形秒桶（滑动窗口统计）</li>
 *   <li>XACK 确认</li>
 *   <li>pending 恢复：idle 超过阈值的消息 XCLAIM 回本消费者重试；
 *       重试次数超限转死信流（click-stream-dlq）后 ACK 丢弃</li>
 * </ol></p>
 *
 * <p>兼容性说明：Redis 5.0 无 XAUTOCLAIM（6.2+），死信恢复用 XCLAIM + XPENDING 实现。</p>
 */
@Slf4j
@Component
public class ClickEventStreamConsumer implements SmartLifecycle {

    private final StringRedisTemplate redisTemplate;
    private final ClickEventMapper clickEventMapper;
    private final SlidingWindowRingBuffer ringBuffer;
    private final ShortLinkMetrics metrics;
    private final ShortLinkProperties.Stream config;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService executor;

    public ClickEventStreamConsumer(StringRedisTemplate redisTemplate,
                                    ClickEventMapper clickEventMapper,
                                    ShortLinkMetrics metrics,
                                    ShortLinkProperties properties) {
        this.redisTemplate = redisTemplate;
        this.clickEventMapper = clickEventMapper;
        this.metrics = metrics;
        this.config = properties.getStream();
        this.ringBuffer = new SlidingWindowRingBuffer(config.getWindowSeconds());
        this.executor = Executors.newFixedThreadPool(config.getConsumerThreads(), runnable -> {
            Thread t = new Thread(runnable, "stream-consumer");
            t.setDaemon(false);
            return t;
        });
    }

    @Override
    public void start() {
        ensureGroup();
        if (running.compareAndSet(false, true)) {
            for (int i = 0; i < config.getConsumerThreads(); i++) {
                executor.submit(this::consumeLoop);
            }
            log.info("stream consumer started: group={}, threads={}, batchSize={}",
                    RedisKeys.CLICK_STREAM_GROUP, config.getConsumerThreads(), config.getBatchSize());
        }
    }

    @Override
    public void stop() {
        running.set(false);
        executor.shutdownNow();
        log.info("stream consumer stopped");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    /** 消费者组不存在则创建（stream 不存在时 MKSTREAM 自动建） */
    private void ensureGroup() {
        try {
            redisTemplate.opsForStream().createGroup(RedisKeys.CLICK_STREAM, ReadOffset.from("0"), RedisKeys.CLICK_STREAM_GROUP);
            log.info("consumer group created: {}", RedisKeys.CLICK_STREAM_GROUP);
        } catch (Exception e) {
            // BUSYGROUP：组已存在，忽略
        }
    }

    private void consumeLoop() {
        String consumerName = "consumer-" + Thread.currentThread().getId();
        while (running.get()) {
            try {
                // 1. 优先恢复 pending（消费失败遗留）
                recoverPending(consumerName);
                // 2. 拉取新消息
                List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                        Consumer.from(RedisKeys.CLICK_STREAM_GROUP, consumerName),
                        StreamReadOptions.empty().count(config.getBatchSize()).block(Duration.ofMillis(config.getPollTimeoutMs())),
                        StreamOffset.create(RedisKeys.CLICK_STREAM, ReadOffset.lastConsumed()));
                if (records == null || records.isEmpty()) {
                    continue;
                }
                // 3. 批量落库（幂等）+ 更新滑动窗口
                List<ClickEvent> events = new ArrayList<>(records.size());
                for (MapRecord<String, Object, Object> record : records) {
                    events.add(toClickEvent(record));
                }
                clickEventMapper.insertIgnoreBatch(events);
                for (ClickEvent event : events) {
                    ringBuffer.record(event.getShortCode(), event.getClickTime().atZone(ZoneId.systemDefault()).toEpochSecond());
                }
                // 4. ACK
                redisTemplate.opsForStream().acknowledge(RedisKeys.CLICK_STREAM, RedisKeys.CLICK_STREAM_GROUP,
                        records.stream().map(MapRecord::getId).map(Object::toString).toArray(String[]::new));
                // 5. lag 指标采样
                updateLagGauge();
            } catch (Exception e) {
                metrics.recordConsumeFailed();
                log.error("stream consume error, will retry via pending", e);
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
    }

    /** pending 恢复：XCLAIM idle 超时消息 → 重试落库；超重试上限携完整消息体转死信 */
    private void recoverPending(String consumerName) {
        try {
            PendingMessagesSummary summary = redisTemplate.opsForStream()
                    .pending(RedisKeys.CLICK_STREAM, RedisKeys.CLICK_STREAM_GROUP);
            if (summary.getTotalPendingMessages() == 0) {
                return;
            }
            PendingMessages pending = redisTemplate.opsForStream()
                    .pending(RedisKeys.CLICK_STREAM, RedisKeys.CLICK_STREAM_GROUP, Range.unbounded(), 100L);
            List<String> claimIds = new ArrayList<>();
            List<String> dlqIds = new ArrayList<>();
            for (PendingMessage message : pending) {
                if (message.getTotalDeliveryCount() > config.getMaxRetry()) {
                    dlqIds.add(message.getIdAsString());
                } else {
                    claimIds.add(message.getIdAsString());
                }
            }
            // 重试超限：携完整消息体转死信流（保留现场，支持事后复盘与重放）后 ACK
            moveToDlq(consumerName, dlqIds);
            if (claimIds.isEmpty()) {
                return;
            }
            List<MapRecord<String, Object, Object>> claimed = redisTemplate.opsForStream().claim(
                    RedisKeys.CLICK_STREAM, RedisKeys.CLICK_STREAM_GROUP, consumerName,
                    XClaimOptions.minIdle(Duration.ofMillis(config.getClaimIdleMs())).ids(claimIds.toArray(new String[0])));
            if (claimed != null && !claimed.isEmpty()) {
                List<ClickEvent> events = new ArrayList<>(claimed.size());
                for (MapRecord<String, Object, Object> record : claimed) {
                    events.add(toClickEvent(record));
                }
                clickEventMapper.insertIgnoreBatch(events);
                for (ClickEvent event : events) {
                    ringBuffer.record(event.getShortCode(), event.getClickTime().atZone(ZoneId.systemDefault()).toEpochSecond());
                }
                redisTemplate.opsForStream().acknowledge(RedisKeys.CLICK_STREAM, RedisKeys.CLICK_STREAM_GROUP,
                        claimed.stream().map(MapRecord::getId).map(Object::toString).toArray(String[]::new));
                log.info("recovered {} pending messages", claimed.size());
            }
        } catch (Exception e) {
            // 恢复失败不中断主循环（下轮再试）
            log.warn("recover pending failed: {}", e.getMessage());
        }
    }
    
    /**
     * 将重试超限的消息转入死信流：先 XCLAIM 取回完整 record，
     * 连同原始字段、原流消息 ID 一起写入 DLQ，再从主流 ACK 移除。
     * 死信保留完整现场，支持事后复盘与重放（旧实现只写 origin 标记导致消息体丢失）。
     */
    private void moveToDlq(String consumerName, List<String> dlqIds) {
        if (dlqIds.isEmpty()) {
            return;
        }
        // minIdle=0：无条件认领（这些消息即将被丢弃，不受 claimIdleMs 限制）
        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().claim(
                RedisKeys.CLICK_STREAM, RedisKeys.CLICK_STREAM_GROUP, consumerName,
                XClaimOptions.minIdle(Duration.ZERO).ids(dlqIds.toArray(new String[0])));
        if (records == null || records.isEmpty()) {
            return;
        }
        for (MapRecord<String, Object, Object> record : records) {
            Map<String, String> body = new java.util.LinkedHashMap<>();
            record.getValue().forEach((k, v) -> body.put(String.valueOf(k), String.valueOf(v)));
            body.put("originStream", RedisKeys.CLICK_STREAM);
            body.put("originId", record.getId().getValue());
            redisTemplate.opsForStream().add(RedisKeys.CLICK_STREAM_DLQ, body);
            redisTemplate.opsForStream().acknowledge(RedisKeys.CLICK_STREAM, RedisKeys.CLICK_STREAM_GROUP,
                    record.getId().getValue());
            log.warn("message moved to DLQ with payload: originId={}, clickId={}",
                    record.getId().getValue(), body.get("clickId"));
        }
    }

    private ClickEvent toClickEvent(MapRecord<String, Object, Object> record) {
        return ClickEvent.builder()
                .clickId(Long.parseLong(String.valueOf(record.getValue().get("clickId"))))
                .shortCode(String.valueOf(record.getValue().get("shortCode")))
                .ip(String.valueOf(record.getValue().get("ip")))
                .userAgent(String.valueOf(record.getValue().get("userAgent")))
                .clickTime(LocalDateTime.parse(String.valueOf(record.getValue().get("clickTime"))))
                .build();
    }

    private void updateLagGauge() {
        try {
            PendingMessagesSummary summary = redisTemplate.opsForStream()
                    .pending(RedisKeys.CLICK_STREAM, RedisKeys.CLICK_STREAM_GROUP);
            metrics.setStreamLag(summary.getTotalPendingMessages());
        } catch (Exception e) {
            // 组不存在等异常忽略
        }
    }

    /** 当前窗口快照（供 TopKPublisher 使用） */
    public java.util.Map<String, Long> snapshot(long nowEpochSecond) {
        return ringBuffer.snapshot(nowEpochSecond);
    }
}
