package com.shortlink.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.github.benmanes.caffeine.cache.Cache;
import com.shortlink.common.exception.BizException;
import com.shortlink.common.model.ErrorCode;
import com.shortlink.common.util.SnowflakeIdGenerator;
import com.shortlink.domain.entity.ApiKey;
import com.shortlink.domain.entity.ShortLink;
import com.shortlink.infra.cache.ShortLinkCacheEntry;
import com.shortlink.infra.config.ShortLinkProperties;
import com.shortlink.infra.mapper.ApiKeyMapper;
import com.shortlink.infra.mapper.ShortLinkMapper;
import com.shortlink.infra.redis.BloomFilterService;
import com.shortlink.infra.redis.LuaRateLimiter;
import com.shortlink.infra.security.UrlBlacklistService;
import com.shortlink.service.dto.CreateShortLinkCommand;
import com.shortlink.service.dto.ShortLinkDTO;
import com.shortlink.service.impl.ShortLinkServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * ShortLinkService 单元测试（mock 所有外部依赖）。
 */
@ExtendWith(MockitoExtension.class)
class ShortLinkServiceTest {

    @BeforeAll
    static void initTableInfo() {
        // MyBatis-Plus lambda wrapper 需要表元数据缓存，纯 UT 无 Spring 上下文需手动初始化
        TableInfoHelper.initTableInfo(
                new MapperBuilderAssistant(new MybatisConfiguration(), ""), ShortLink.class);
    }

    @Mock ShortLinkMapper shortLinkMapper;
    @Mock SnowflakeIdGenerator snowflakeIdGenerator;
    @Mock BloomFilterService bloomFilterService;
    @Mock LuaRateLimiter rateLimiter;
    @Mock RedissonClient redissonClient;
    @Mock Cache<String, ShortLinkCacheEntry> shortLinkLocalCache;
    @Mock UrlBlacklistService urlBlacklistService;
    @Mock ShortLinkProperties properties;
    @Mock ApiKeyMapper apiKeyMapper;
    @Mock RBucket rBucket;

    ShortLinkServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ShortLinkServiceImpl(
                shortLinkMapper, snowflakeIdGenerator, bloomFilterService,
                rateLimiter, redissonClient, shortLinkLocalCache,
                urlBlacklistService, properties, apiKeyMapper);
    }

    @Test
    void create_success() {
        // Arrange
        CreateShortLinkCommand cmd = new CreateShortLinkCommand("https://example.com/page", null, null);
        ShortLinkProperties.RateLimit rateLimit = new ShortLinkProperties.RateLimit();
        rateLimit.setEnabled(false);
        when(properties.getRateLimit()).thenReturn(rateLimit);
        when(properties.isDedupByUrl()).thenReturn(true);
        when(urlBlacklistService.isBlocked(anyString())).thenReturn(false);
        when(shortLinkMapper.selectOne(any())).thenReturn(null); // 无重复
        when(snowflakeIdGenerator.nextId()).thenReturn(123456789L);
        when(shortLinkMapper.insert(any(ShortLink.class))).thenReturn(1);
        when(redissonClient.getBucket(anyString())).thenReturn(rBucket);
        ShortLinkProperties.LocalCache localCache = new ShortLinkProperties.LocalCache();
        when(properties.getLocalCache()).thenReturn(localCache);

        // Act
        ShortLinkDTO result = service.create(cmd, 1L);

        // Assert
        assertThat(result).isNotNull();
        assertThat(result.shortCode()).isNotBlank();
        assertThat(result.originUrl()).isEqualTo("https://example.com/page");
        verify(bloomFilterService).add(anyString());
        verify(shortLinkLocalCache).put(anyString(), any(ShortLinkCacheEntry.class));
    }

    @Test
    void create_invalidUrl_throwsBizException() {
        CreateShortLinkCommand cmd = new CreateShortLinkCommand("not-a-url", null, null);

        assertThatThrownBy(() -> service.create(cmd, 1L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.URL_INVALID));
    }

    @Test
    void create_ssrfBlocked_throwsBizException() {
        CreateShortLinkCommand cmd = new CreateShortLinkCommand("http://169.254.169.254/latest/meta-data/", null, null);

        assertThatThrownBy(() -> service.create(cmd, 1L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.URL_SSRF_BLOCKED));
    }

    @Test
    void create_blacklistedDomain_throwsBizException() {
        CreateShortLinkCommand cmd = new CreateShortLinkCommand("https://evil.example.com/malware", null, null);
        when(urlBlacklistService.isBlocked("evil.example.com")).thenReturn(true);

        assertThatThrownBy(() -> service.create(cmd, 1L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.URL_BLOCKED));
    }

    @Test
    void create_rateLimited_throwsBizException() {
        CreateShortLinkCommand cmd = new CreateShortLinkCommand("https://example.com", null, null);
        ShortLinkProperties.RateLimit rateLimit = new ShortLinkProperties.RateLimit();
        rateLimit.setEnabled(true);
        rateLimit.setWritePerSecond(10);
        rateLimit.setBurstMultiplier(2);
        when(properties.getRateLimit()).thenReturn(rateLimit);
        when(urlBlacklistService.isBlocked(anyString())).thenReturn(false);
        ApiKey apiKey = ApiKey.builder().id(1L).writeQuota(10).build();
        when(apiKeyMapper.selectById(1L)).thenReturn(apiKey);
        when(rateLimiter.tryAcquire(anyString(), anyLong(), anyLong(), anyLong())).thenReturn(false);

        assertThatThrownBy(() -> service.create(cmd, 1L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode()).isEqualTo(ErrorCode.RATE_LIMITED));
    }

    @Test
    void delete_notOwned_throws404() {
        // 其他 key 创建的短链，当前 key 尝试删除
        ShortLink existing = ShortLink.builder()
                .id(1L).shortCode("abc123").apiKeyId(999L).isDeleted(0).build();
        when(shortLinkMapper.selectOne(any())).thenReturn(existing);

        assertThatThrownBy(() -> service.delete("abc123", 1L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .isEqualTo(ErrorCode.SHORT_CODE_NOT_FOUND));
    }

    @Test
    void delete_owned_success() {
        ShortLink existing = ShortLink.builder()
                .id(1L).shortCode("abc123").apiKeyId(1L).isDeleted(0).build();
        when(shortLinkMapper.selectOne(any())).thenReturn(existing);
        when(shortLinkMapper.update(any(), any())).thenReturn(1);
        when(redissonClient.getBucket(anyString())).thenReturn(rBucket);

        service.delete("abc123", 1L);

        verify(shortLinkLocalCache).invalidate("abc123");
        verify(rBucket).delete();
    }

    @Test
    void delete_notFound_throws404() {
        when(shortLinkMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> service.delete("nonexist", 1L))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getErrorCode())
                        .isEqualTo(ErrorCode.SHORT_CODE_NOT_FOUND));
    }
}
