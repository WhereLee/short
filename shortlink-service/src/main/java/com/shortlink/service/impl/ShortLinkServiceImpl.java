package com.shortlink.service.impl;

import com.shortlink.common.exception.BizException;
import com.shortlink.common.model.ErrorCode;
import com.shortlink.common.util.Base62;
import com.shortlink.common.util.Md5Utils;
import com.shortlink.common.util.SnowflakeIdGenerator;
import com.shortlink.common.util.UrlUtils;
import com.shortlink.domain.entity.ShortLink;
import com.shortlink.infra.config.ShortLinkProperties;
import com.shortlink.infra.mapper.ShortLinkMapper;
import com.shortlink.infra.redis.BloomFilterService;
import com.shortlink.infra.redis.LuaRateLimiter;
import com.shortlink.infra.redis.RedisKeys;
import com.shortlink.service.ShortLinkService;
import com.shortlink.service.dto.CreateShortLinkCommand;
import com.shortlink.service.dto.ShortLinkDTO;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.github.benmanes.caffeine.cache.Cache;
import io.micrometer.observation.annotation.Observed;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * 写链路：生成短链。
 *
 * <p>链路：URL 校验 -> 分布式限流 -> urlHash 幂等查重 -> 雪花 ID + Base62 ->
 * MySQL 落库（唯一索引兜底冲突重试）-> 同步置位布隆过滤器 -> 缓存预热 -> 返回。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
@Observed(name = "shortlink.create")
public class ShortLinkServiceImpl implements ShortLinkService {

    /** 短码唯一索引冲突的最大重试次数（雪花 ID 冲突概率极低，重试为防御性设计） */
    private static final int MAX_CONFLICT_RETRY = 3;

    private final ShortLinkMapper shortLinkMapper;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final BloomFilterService bloomFilterService;
    private final LuaRateLimiter rateLimiter;
    private final RedissonClient redissonClient;
    private final Cache<String, String> shortLinkLocalCache;
    private final ShortLinkProperties properties;

    @Override
    public ShortLinkDTO create(CreateShortLinkCommand command) {
        String url = command.originUrl().trim();

        // 1. URL 格式校验（协议白名单）
        if (!UrlUtils.isValidHttpUrl(url)) {
            throw new BizException(ErrorCode.URL_INVALID);
        }

        // 2. 分布式令牌桶限流（写接口独立配额）
        ShortLinkProperties.RateLimit rate = properties.getRateLimit();
        if (rate.isEnabled()
                && !rateLimiter.tryAcquire(RedisKeys.RATE_BUCKET_WRITE,
                rate.getWritePerSecond(), rate.getWritePerSecond() * rate.getBurstMultiplier(), 1)) {
            throw new BizException(ErrorCode.RATE_LIMITED);
        }

        String urlHash = Md5Utils.md5Hex(url);

        // 3. 幂等查重：同一长链复用已生成的短链
        ShortLink existing = shortLinkMapper.selectOne(
                Wrappers.<ShortLink>lambdaQuery()
                        .eq(ShortLink::getUrlHash, urlHash)
                        .last("LIMIT 1"));
        if (existing != null) {
            return toDto(existing);
        }

        // 4. 生成短码并落库（唯一索引冲突时重试）
        for (int attempt = 0; attempt < MAX_CONFLICT_RETRY; attempt++) {
            long id = snowflakeIdGenerator.nextId();
            String shortCode = Base62.encode(id);
            ShortLink link = ShortLink.builder()
                    .id(id)
                    .shortCode(shortCode)
                    .urlHash(urlHash)
                    .originUrl(url)
                    .build();
            try {
                shortLinkMapper.insert(link);
                // 5. 同步置位布隆过滤器（必须在对外可用前完成，否则新短码被读链路误拦截）
                bloomFilterService.add(shortCode);
                // 6. 缓存预热：写路径顺带填充 L1/L2，读压测首次即命中
                warmCache(shortCode, url);
                return toDto(link);
            } catch (DuplicateKeyException e) {
                // 并发下同 url 或同短码已被插入：查回已有记录，短码冲突则重试
                ShortLink byCode = shortLinkMapper.selectOne(
                        Wrappers.<ShortLink>lambdaQuery().eq(ShortLink::getShortCode, shortCode));
                if (byCode != null && byCode.getUrlHash().equals(urlHash)) {
                    return toDto(byCode);
                }
                if (attempt == MAX_CONFLICT_RETRY - 1) {
                    log.error("short code conflict after {} retries, urlHash={}", MAX_CONFLICT_RETRY, urlHash);
                    throw new BizException(ErrorCode.SHORT_CODE_CONFLICT);
                }
            }
        }
        throw new BizException(ErrorCode.SHORT_CODE_CONFLICT);
    }

    private void warmCache(String shortCode, String url) {
        shortLinkLocalCache.put(shortCode, url);
        RBucket<String> bucket = redissonClient.getBucket(RedisKeys.shortLinkKey(shortCode));
        bucket.set(url, Duration.ofSeconds(properties.getLocalCache().getExpireSeconds() * 2));
    }

    private ShortLinkDTO toDto(ShortLink link) {
        return new ShortLinkDTO(
                link.getShortCode(),
                link.getOriginUrl(),
                properties.getBaseUrl() + "/" + link.getShortCode());
    }
}
