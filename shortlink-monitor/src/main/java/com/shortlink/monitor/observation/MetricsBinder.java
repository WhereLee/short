package com.shortlink.monitor.observation;

import com.shortlink.infra.metrics.ShortLinkMetrics;
import com.shortlink.infra.redis.BloomFilterService;
import com.shortlink.infra.redis.LuaRateLimiter;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Properties;

/**
 * 指标绑定器：将业务采样源（布隆过滤器统计、限流计数、Stream lag、Redis 阻塞信号）
 * 绑定为 Prometheus Gauge。集中绑定，避免指标注册散落各处。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MetricsBinder {

    private final ShortLinkMetrics metrics;
    private final BloomFilterService bloomFilterService;
    private final LuaRateLimiter rateLimiter;
    private final StringRedisTemplate stringRedisTemplate;

    @PostConstruct
    public void bind() {
        metrics.bindBloomPassRate(bloomFilterService::passRate);
        // 样本量指标：告警规则 BloomPassRateLow 的样本门槛依赖它，漏绑会导致告警永远不触发
        metrics.bindBloomCheckTotal(bloomFilterService::getContainsTotal);
        metrics.bindRateLimitRejected(rateLimiter::getRejectedTotal);
        metrics.bindRedisBlockedClients(this::sampleBlockedClients);
    }

    /**
     * 采样 Redis INFO clients 的 blocked_clients。
     * 持续大于 0 说明有命令阻塞（连接池等待/慢命令堆积），是 Redis 侧压力的直接信号。
     */
    private long sampleBlockedClients() {
        try {
            return stringRedisTemplate.execute((RedisCallback<Long>) connection -> {
                Properties info = connection.serverCommands().info("clients");
                String blocked = info.getProperty("blocked_clients");
                return blocked == null ? 0L : Long.parseLong(blocked);
            });
        } catch (Exception e) {
            log.debug("sample redis blocked_clients failed: {}", e.getMessage());
            return -1;
        }
    }
}
