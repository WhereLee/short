package com.shortlink.stream.topk;

import com.shortlink.infra.config.ShortLinkProperties;
import com.shortlink.infra.redis.RedisKeys;
import com.shortlink.stream.consumer.ClickEventStreamConsumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * TopK 发布器：周期性将滑动窗口聚合结果写入 Redis ZSet。
 *
 * <p>ZSet 结构：member=shortCode，score=窗口内点击数。
 * 写入选前 K，并清理历史排行防止无限增长（TTL 兜底）。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TopKPublisher {

    private final StringRedisTemplate redisTemplate;
    private final ClickEventStreamConsumer streamConsumer;
    private final ShortLinkProperties properties;

    @Scheduled(fixedRateString = "${shortlink.stream.top-k-publish-interval-ms:60000}")
    public void publish() {
        try {
            ShortLinkProperties.Stream config = properties.getStream();
            Map<String, Long> snapshot = streamConsumer.snapshot(Instant.now().getEpochSecond());
            Map<String, Long> topK = snapshot.entrySet().stream()
                    .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                    .limit(config.getTopKSize())
                    .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue, (a, b) -> a, java.util.LinkedHashMap::new));
            if (topK.isEmpty()) {
                return;
            }
            // 清空旧快照 + 写入新快照 + 裁剪到 TopK + TTL 兜底
            String key = RedisKeys.TOPK_MINUTE;
            redisTemplate.delete(key);
            for (Map.Entry<String, Long> entry : topK.entrySet()) {
                redisTemplate.opsForZSet().add(key, entry.getKey(), entry.getValue());
            }
            redisTemplate.opsForZSet().removeRange(key, 0, -(config.getTopKSize() + 1));
            redisTemplate.expire(key, Duration.ofSeconds(config.getWindowSeconds() * 3L));
            log.debug("topK published: {}", topK);
        } catch (Exception e) {
            log.warn("topK publish failed: {}", e.getMessage());
        }
    }
}
