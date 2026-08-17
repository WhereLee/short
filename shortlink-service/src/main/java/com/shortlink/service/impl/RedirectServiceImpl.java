package com.shortlink.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.github.benmanes.caffeine.cache.Cache;
import com.shortlink.common.util.SnowflakeIdGenerator;
import com.shortlink.domain.entity.ClickEvent;
import com.shortlink.domain.entity.ShortLink;
import com.shortlink.infra.cache.ShortLinkCacheEntry;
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
 * 空值以 {@link ShortLinkCacheEntry#EMPTY} 标记短缓存，防止布隆过滤器误判的短码形成穿透风暴。</p>
 *
 * <p>过期/删除语义：DB 回源带 {@code is_deleted=0} 过滤与过期判定；缓存 TTL 与
 * 业务过期时间对齐（L1 由 Expiry 封顶、L2 以 TTL 封顶），链接过期即不可解析。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Observed(name = "shortlink.redirect")
public class RedirectServiceImpl implements RedirectService {

    private final Cache<String, ShortLinkCacheEntry> shortLinkLocalCache;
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
        ShortLinkCacheEntry entry = shortLinkLocalCache.get(shortCode, this::loadFromBackend);
        // 2. 空值/过期判定（Expiry 已让过期条目自动出缓存，此处兼容临界竞态）
        if (entry == null || entry.isEmpty()) {
            return null;
        }
        if (entry.isExpired()) {
            shortLinkLocalCache.invalidate(shortCode);
            return null;
        }
        return entry.url();
    }

    /**
     * 回源加载（仅 L1 未命中时执行，同一 key 由 Caffeine singleflight 保证只回源一次）：
     * 布隆过滤器防穿透 -> Redis L2 -> MySQL L3，并回填 Redis。
     * 返回 {@link ShortLinkCacheEntry#EMPTY} 表示确认不存在（含已删除/已过期）。
     */
    private ShortLinkCacheEntry loadFromBackend(String shortCode) {
        // 布隆过滤器防穿透：判定一定不存在则直接返回空标记（防穿透风暴）
        if (!bloomFilterService.mightContain(shortCode)) {
            return ShortLinkCacheEntry.EMPTY;
        }
        // L2 存储格式：<expireEpochSecond>|<url>，TTL 已在写入时按剩余有效期封顶，命中即可信
        RBucket<String> bucket = redissonClient.getBucket(RedisKeys.shortLinkKey(shortCode));
        String cached = bucket.get();
        if (cached != null) {
            ShortLinkCacheEntry entry = ShortLinkCacheEntry.decodeL2(cached);
            if (entry.isEmpty()) {
                return ShortLinkCacheEntry.EMPTY;
            }
            if (!entry.isExpired()) {
                return entry;
            }
            // 已过期：主动清掉 L2 残留，回源 DB 确认
            bucket.delete();
        }
        ShortLink link = shortLinkMapper.selectOne(
                Wrappers.<ShortLink>lambdaQuery()
                        .eq(ShortLink::getShortCode, shortCode)
                        .eq(ShortLink::getIsDeleted, 0));
        if (link == null) {
            // 布隆过滤器误判（或已删除），穿透到 DB：计数 + 空值短缓存防风暴
            metrics.recordCachePenetration();
            return ShortLinkCacheEntry.EMPTY;
        }
        if (link.getExpireTime() != null && link.getExpireTime().isBefore(LocalDateTime.now())) {
            // 已过期：视同不存在（不计穿透，BF 置位合法；空值短缓存防重复回源）
            return ShortLinkCacheEntry.EMPTY;
        }
        // 回填 L2：TTL 与剩余有效期取小，保证过期即从缓存消失
        ShortLinkCacheEntry entry = new ShortLinkCacheEntry(link.getOriginUrl(), link.getExpireTime());
        long ttl = ShortLinkCacheEntry.ttlSeconds(link.getExpireTime(),
                properties.getLocalCache().getExpireSeconds() * 2);
        if (ttl > 0) {
            bucket.set(entry.encodeL2(), Duration.ofSeconds(ttl));
        }
        return entry;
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
                Wrappers.<ShortLink>lambdaQuery()
                        .eq(ShortLink::getShortCode, shortCode)
                        .eq(ShortLink::getIsDeleted, 0));
    }
}
