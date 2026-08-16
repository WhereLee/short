package com.shortlink.infra.config;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * 本地缓存（L1）配置。
 *
 * <p>{@code get(key, loader)} 内置 singleflight 语义（同 key 并发加载只回源一次），
 * 天然防缓存击穿。</p>
 */
@Configuration
@RequiredArgsConstructor
public class LocalCacheConfig {

    private final ShortLinkProperties properties;

    @Bean
    public Cache<String, String> shortLinkLocalCache() {
        ShortLinkProperties.LocalCache config = properties.getLocalCache();
        return Caffeine.newBuilder()
                .maximumSize(config.getMaximumSize())
                .expireAfterWrite(Duration.ofSeconds(config.getExpireSeconds()))
                .recordStats()
                .build();
    }
}
