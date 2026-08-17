package com.shortlink.infra.config;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.shortlink.infra.cache.ShortLinkCacheEntry;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 本地缓存（L1）配置。
 *
 * <p>{@code get(key, loader)} 内置 singleflight 语义（同 key 并发加载只回源一次），
 * 天然防缓存击穿。</p>
 *
 * <p>TTL 策略：默认 {@code expireAfterWrite} 配置值；带业务过期时间的条目
 * 用 {@link Expiry} 按剩余有效期封顶，保证"链接过期即从 L1 消失"，
 * 不会因缓存未失效而继续重定向。</p>
 */
@Configuration
@RequiredArgsConstructor
public class LocalCacheConfig {

    private final ShortLinkProperties properties;

    @Bean
    public Cache<String, ShortLinkCacheEntry> shortLinkLocalCache() {
        ShortLinkProperties.LocalCache config = properties.getLocalCache();
        long defaultTtlNanos = Duration.ofSeconds(config.getExpireSeconds()).toNanos();
        return Caffeine.newBuilder()
                .maximumSize(config.getMaximumSize())
                .expireAfter(new Expiry<String, ShortLinkCacheEntry>() {
                    @Override
                    public long expireAfterCreate(String key, ShortLinkCacheEntry value, long currentTime) {
                        return cappedTtlNanos(value, defaultTtlNanos);
                    }

                    @Override
                    public long expireAfterUpdate(String key, ShortLinkCacheEntry value,
                                                  long currentTime, long currentDuration) {
                        return cappedTtlNanos(value, defaultTtlNanos);
                    }

                    @Override
                    public long expireAfterRead(String key, ShortLinkCacheEntry value,
                                                long currentTime, long currentDuration) {
                        return currentDuration;
                    }
                })
                .recordStats()
                .build();
    }

    /** 默认 TTL 与业务剩余有效期取小；无过期时间或空值标记条目用默认 TTL */
    private static long cappedTtlNanos(ShortLinkCacheEntry value, long defaultTtlNanos) {
        LocalDateTime expireTime = value == null ? null : value.expireTime();
        if (expireTime == null) {
            return defaultTtlNanos;
        }
        long remainSeconds = ShortLinkCacheEntry.ttlSeconds(expireTime, Long.MAX_VALUE / 2);
        return Math.min(defaultTtlNanos, Duration.ofSeconds(remainSeconds).toNanos());
    }
}
