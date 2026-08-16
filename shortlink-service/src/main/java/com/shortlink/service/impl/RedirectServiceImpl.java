package com.shortlink.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.github.benmanes.caffeine.cache.Cache;
import com.shortlink.common.util.SnowflakeIdGenerator;
import com.shortlink.domain.entity.ClickEvent;
import com.shortlink.domain.entity.ShortLink;
import com.shortlink.infra.config.ShortLinkProperties;
import com.shortlink.infra.mapper.ShortLinkMapper;
import com.shortlink.infra.redis.BloomFilterService;
import com.shortlink.infra.redis.RedisKeys;
import com.shortlink.infra.stream.ClickEventAsyncService;
import com.shortlink.infra.metrics.ShortLinkMetrics;
import com.shortlink.service.RedirectService;
import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 读链路：短码解析与点击记录。
 *
 * <p>三级缓存：Caffeine L1（{@code get(key, loader)} 防击穿，热路径零 Redis 依赖）
 * -> 布隆过滤器（仅未命中 L1 时防穿透）-> Redis L2 -> MySQL L3。
 * 空值以 {@link #EMPTY_MARKER} 标记短缓存，防止布隆过滤器误判的短码形成穿透风暴。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Observed(name = "shortlink.redirect")
public class RedirectServiceImpl implements RedirectService {

    /** 空值标记：Caffeine 不允许缓存 null，用不可达标记代替（TTL 与 L1 一致） */
    private static final String EMPTY_MARKER = "\u0000";

    private final Cache<String, String> shortLinkLocalCache;
    private final RedissonClient redissonClient;
    private final ShortLinkMapper shortLinkMapper;
    private final BloomFilterService bloomFilterService;
    private final ClickEventAsyncService clickEventAsyncService;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final ShortLinkProperties properties;
    private final ShortLinkMetrics metrics;

    @Override
    public String resolve(String shortCode) {
        // 1. Caffeine L1 优先：命中直接返回（热路径完全本地化，避免每次请求打 Redis）
        String value = shortLinkLocalCache.get(shortCode, this::loadFromBackend);
        // 2. 空值标记转换
        return EMPTY_MARKER.equals(value) ? null : value;
    }

    /**
     * 回源加载（仅 L1 未命中时执行，同一 key 由 Caffeine singleflight 保证只回源一次）：
     * 布隆过滤器防穿透 -> Redis L2 -> MySQL L3，并回填 Redis。
     * 返回 {@link #EMPTY_MARKER} 表示确认不存在。
     */
    private String loadFromBackend(String shortCode) {
        // 布隆过滤器防穿透：判定一定不存在则直接返回空标记（防穿透风暴）
        if (!bloomFilterService.mightContain(shortCode)) {
            return EMPTY_MARKER;
        }
        RBucket<String> bucket = redissonClient.getBucket(RedisKeys.shortLinkKey(shortCode));
        String cached = bucket.get();
        if (cached != null) {
            return cached;
        }
        ShortLink link = shortLinkMapper.selectOne(
                Wrappers.<ShortLink>lambdaQuery().eq(ShortLink::getShortCode, shortCode));
        if (link == null) {
            // 布隆过滤器误判（或已删除），穿透到 DB：计数 + 空值短缓存防风暴
            metrics.recordCachePenetration();
            return EMPTY_MARKER;
        }
        bucket.set(link.getOriginUrl(), Duration.ofSeconds(properties.getLocalCache().getExpireSeconds() * 2));
        return link.getOriginUrl();
    }

    @Override
    public void recordClick(String shortCode, String ip, String userAgent) {
        ClickEvent event = ClickEvent.builder()
                .clickId(snowflakeIdGenerator.nextId())
                .shortCode(shortCode)
                .ip(ip)
                .userAgent(userAgent)
                .clickTime(LocalDateTime.now())
                .build();
        clickEventAsyncService.send(event);
    }

    @Override
    public ShortLink findInDb(String shortCode) {
        return shortLinkMapper.selectOne(
                Wrappers.<ShortLink>lambdaQuery().eq(ShortLink::getShortCode, shortCode));
    }
}
