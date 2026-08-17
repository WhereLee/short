package com.shortlink.service.impl;

import com.shortlink.common.exception.BizException;
import com.shortlink.common.model.ErrorCode;
import com.shortlink.common.util.Base62;
import com.shortlink.common.util.Md5Utils;
import com.shortlink.common.util.ShortCodeValidator;
import com.shortlink.common.util.SnowflakeIdGenerator;
import com.shortlink.common.util.UrlUtils;
import com.shortlink.domain.entity.ShortLink;
import com.shortlink.infra.cache.ShortLinkCacheEntry;
import com.shortlink.infra.config.ShortLinkProperties;
import com.shortlink.infra.mapper.ShortLinkMapper;
import com.shortlink.domain.entity.ApiKey;
import com.shortlink.infra.mapper.ApiKeyMapper;
import com.shortlink.infra.redis.BloomFilterService;
import com.shortlink.infra.redis.LuaRateLimiter;
import com.shortlink.infra.redis.RedisKeys;
import com.shortlink.infra.security.UrlBlacklistService;
import com.shortlink.service.ShortLinkService;
import com.shortlink.service.dto.ShortLinkDTO;
import com.shortlink.service.dto.CreateShortLinkCommand;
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
import java.time.LocalDateTime;

/**
 * 写链路：生成与管理短链。
 *
 * <p>创建链路：URL 格式校验 -> 域名黑名单门禁 -> 分布式限流 -> urlHash 幂等查重（可配置）->
 * 雪花 ID + Base62（或自定义短码）-> MySQL 落库（唯一索引兜底）-> 同步置位布隆过滤器 ->
 * 缓存预热（TTL 与过期时间对齐）-> 返回。</p>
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
    private final Cache<String, ShortLinkCacheEntry> shortLinkLocalCache;
    private final UrlBlacklistService urlBlacklistService;
    private final ShortLinkProperties properties;

    private final ApiKeyMapper apiKeyMapper;

    @Override
    public ShortLinkDTO create(CreateShortLinkCommand command, Long apiKeyId) {
        String url = command.originUrl().trim();

        // 1. URL 格式校验（协议白名单）
        if (!UrlUtils.isValidHttpUrl(url)) {
            throw new BizException(ErrorCode.URL_INVALID);
        }

        // 1.5 SSRF 防护：拒绝指向内网地址的短链
        if (!UrlUtils.isSafePublicUrl(url)) {
            log.warn("SSRF blocked: url={}", url);
            throw new BizException(ErrorCode.URL_SSRF_BLOCKED);
        }

        // 2. 域名黑名单门禁（安全校验：短链是钓鱼链接的温床，封禁域名拒绝服务）
        String host = UrlUtils.extractHost(url);
        if (urlBlacklistService.isBlocked(host)) {
            log.warn("url blocked by blacklist: host={}", host);
            throw new BizException(ErrorCode.URL_BLOCKED);
        }

        // 3. 分布式令牌桶限流（按 API Key 独立配额）
        ShortLinkProperties.RateLimit rate = properties.getRateLimit();
        if (rate.isEnabled() && apiKeyId != null) {
            ApiKey apiKey = apiKeyMapper.selectById(apiKeyId);
            int writeQuota = apiKey != null ? apiKey.getWriteQuota() : (int) rate.getWritePerSecond();
            String bucketKey = RedisKeys.rateWriteKey(apiKeyId);
            if (!rateLimiter.tryAcquire(bucketKey, writeQuota,
                    (long) (writeQuota * rate.getBurstMultiplier()), 1)) {
                throw new BizException(ErrorCode.RATE_LIMITED);
            }
        } else if (rate.isEnabled()) {
            // 元 apiKeyId 时使用全局配额（兼容预置数据等场景）
            if (!rateLimiter.tryAcquire(RedisKeys.RATE_BUCKET_WRITE,
                    rate.getWritePerSecond(), rate.getWritePerSecond() * rate.getBurstMultiplier(), 1)) {
                throw new BizException(ErrorCode.RATE_LIMITED);
            }
        }

        // 4. 可选参数归一化：自定义短码（语义优先，跳过 urlHash 去重）与过期时间
        String customCode = normalizeCustomCode(command.customCode());
        boolean dedup = properties.isDedupByUrl() && customCode == null;
        if (dedup) {
            // 幂等查重：同一长链复用已生成的短链
            ShortLink existing = shortLinkMapper.selectOne(
                    Wrappers.<ShortLink>lambdaQuery()
                            .eq(ShortLink::getUrlHash, Md5Utils.md5Hex(url))
                            .last("LIMIT 1"));
            if (existing != null) {
                return toDto(existing);
            }
        }
        // 过期时间对齐到整秒：MySQL DATETIME 为秒精度，若保留毫秒/纳秒，落库截断后
        // 读出的过期时间会早于实际到期时刻，导致短 TTL 链接被提前判定过期
        LocalDateTime expireTime = command.expireSeconds() == null
                ? null : LocalDateTime.now().plusSeconds(command.expireSeconds()).withNano(0);

        // 5. 生成短码并落库（唯一索引冲突时重试；自定义短码被占用直接报错）
        for (int attempt = 0; attempt < MAX_CONFLICT_RETRY; attempt++) {
            long id = snowflakeIdGenerator.nextId();
            String shortCode = customCode != null ? customCode : Base62.encode(id);
            // 关闭去重时 urlHash 掺入 id 避开唯一索引冲突（仅占位，不承担幂等职责）
            String urlHash = dedup ? Md5Utils.md5Hex(url) : Md5Utils.md5Hex(url + "#" + id);
            ShortLink link = ShortLink.builder()
                    .id(id)
                    .shortCode(shortCode)
                    .urlHash(urlHash)
                    .originUrl(url)
                    .expireTime(expireTime)
                    .isDeleted(0)
                    .apiKeyId(apiKeyId)
                    .build();
            try {
                shortLinkMapper.insert(link);
                // 6. 同步置位布隆过滤器（必须在对外可用前完成，否则新短码被读链路误拦截）
                bloomFilterService.add(shortCode);
                // 7. 缓存预热：写路径顺带填充 L1/L2，读压测首次即命中
                warmCache(link);
                return toDto(link);
            } catch (DuplicateKeyException e) {
                // 自定义短码被占用：不重试，直接冲突报错
                if (customCode != null) {
                    throw new BizException(ErrorCode.SHORT_CODE_CONFLICT);
                }
                // 并发竞态：去重模式下 url_hash 被先一步插入 → 查回复用；否则视为短码冲突重试
                if (dedup) {
                    ShortLink byHash = shortLinkMapper.selectOne(
                            Wrappers.<ShortLink>lambdaQuery()
                                    .eq(ShortLink::getUrlHash, urlHash)
                                    .last("LIMIT 1"));
                    if (byHash != null) {
                        return toDto(byHash);
                    }
                }
                if (attempt == MAX_CONFLICT_RETRY - 1) {
                    log.error("short code conflict after {} retries, urlHash={}", MAX_CONFLICT_RETRY, urlHash);
                    throw new BizException(ErrorCode.SHORT_CODE_CONFLICT);
                }
            }
        }
        throw new BizException(ErrorCode.SHORT_CODE_CONFLICT);
    }

    @Override
    public void delete(String shortCode, Long apiKeyId) {
        if (!ShortCodeValidator.isValid(shortCode)) {
            throw new BizException(ErrorCode.PARAM_ERROR);
        }
        // 归属校验：只能删除自己 API Key 创建的短链
        ShortLink existing = shortLinkMapper.selectOne(
                Wrappers.<ShortLink>lambdaQuery()
                        .eq(ShortLink::getShortCode, shortCode)
                        .eq(ShortLink::getIsDeleted, 0)
                        .last("LIMIT 1"));
        if (existing == null) {
            throw new BizException(ErrorCode.SHORT_CODE_NOT_FOUND);
        }
        if (apiKeyId != null && existing.getApiKeyId() != null
                && !apiKeyId.equals(existing.getApiKeyId())) {
            throw new BizException(ErrorCode.SHORT_CODE_NOT_FOUND); // 统一返回 404，不泄露“存在但非你的”信息
        }
        // 逻辑删除（幂等：已删除/不存在统一报 404）
        int updated = shortLinkMapper.update(null,
                Wrappers.<ShortLink>lambdaUpdate()
                        .set(ShortLink::getIsDeleted, 1)
                        .eq(ShortLink::getShortCode, shortCode)
                        .eq(ShortLink::getIsDeleted, 0));
        if (updated == 0) {
            throw new BizException(ErrorCode.SHORT_CODE_NOT_FOUND);
        }
        // 驱逐 L1/L2 缓存；BF 置位不可撤销（BF 不支持删除），删除后访问会过 BF 再被
        // DB 的 is_deleted=0 条件拦下返回 404，语义正确，仅多一次回源开销
        shortLinkLocalCache.invalidate(shortCode);
        redissonClient.getBucket(RedisKeys.shortLinkKey(shortCode)).delete();
        log.info("short link deleted: {}", shortCode);
    }

    /** 自定义短码归一化：空白视为未提供；非法字符集报参数错 */
    private String normalizeCustomCode(String customCode) {
        if (customCode == null || customCode.isBlank()) {
            return null;
        }
        String code = customCode.trim();
        if (!ShortCodeValidator.isValidCustomCode(code)) {
            throw new BizException(ErrorCode.PARAM_ERROR);
        }
        return code;
    }

    /** 缓存预热：L1 直接 put（Expiry 自动按剩余有效期封顶 TTL）；L2 TTL 与过期时间取小 */
    private void warmCache(ShortLink link) {
        ShortLinkCacheEntry entry = new ShortLinkCacheEntry(link.getOriginUrl(), link.getExpireTime());
        shortLinkLocalCache.put(link.getShortCode(), entry);
        long ttl = ShortLinkCacheEntry.ttlSeconds(link.getExpireTime(),
                properties.getLocalCache().getExpireSeconds() * 2);
        if (ttl <= 0) {
            return;
        }
        RBucket<String> bucket = redissonClient.getBucket(RedisKeys.shortLinkKey(link.getShortCode()));
        bucket.set(entry.encodeL2(), Duration.ofSeconds(ttl));
    }

    private ShortLinkDTO toDto(ShortLink link) {
        return new ShortLinkDTO(
                link.getShortCode(),
                link.getOriginUrl(),
                properties.getBaseUrl() + "/" + link.getShortCode());
    }
}
