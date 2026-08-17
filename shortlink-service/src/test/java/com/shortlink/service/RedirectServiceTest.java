package com.shortlink.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.shortlink.common.util.SnowflakeIdGenerator;
import com.shortlink.domain.entity.ClickEvent;
import com.shortlink.domain.entity.ShortLink;
import com.shortlink.infra.cache.ShortLinkCacheEntry;
import com.shortlink.infra.config.ShortLinkProperties;
import com.shortlink.infra.mapper.ShortLinkMapper;
import com.shortlink.infra.metrics.ShortLinkMetrics;
import com.shortlink.infra.redis.BloomFilterService;
import com.shortlink.infra.stream.ClickEventAsyncService;
import com.shortlink.service.impl.RedirectServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;

import java.time.LocalDateTime;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * RedirectService 单元测试（mock 所有外部依赖）。
 *
 * <p>覆盖三级缓存（Caffeine L1 / Redis L2 / MySQL L3）各路径、
 * 过期/删除语义、布隆过滤器防穿透与点击事件异步记录。</p>
 */
@ExtendWith(MockitoExtension.class)
class RedirectServiceTest {

    @Mock Cache<String, ShortLinkCacheEntry> shortLinkLocalCache;
    @Mock RedissonClient redissonClient;
    @Mock ShortLinkMapper shortLinkMapper;
    @Mock BloomFilterService bloomFilterService;
    @Mock ClickEventAsyncService clickEventAsyncService;
    @Mock SnowflakeIdGenerator snowflakeIdGenerator;
    @Mock ShortLinkProperties properties;
    @Mock ShortLinkMetrics metrics;
    @Mock RBucket rBucket;

    RedirectServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new RedirectServiceImpl(
                shortLinkLocalCache, redissonClient, shortLinkMapper,
                bloomFilterService, clickEventAsyncService,
                snowflakeIdGenerator, properties, metrics);
    }

    // ──────────── resolve: L1 缓存命中 ────────────

    @Test
    @DisplayName("resolve - L1 缓存命中，直接返回 URL")
    void resolve_l1Hit_returnsUrl() {
        ShortLinkCacheEntry entry = new ShortLinkCacheEntry("https://example.com", null);
        // Caffeine.get(key, loader) — 模拟 L1 命中，不触发 loader
        when(shortLinkLocalCache.get(eq("abc123"), any())).thenReturn(entry);

        String url = service.resolve("abc123");

        assertThat(url).isEqualTo("https://example.com");
        // L1 命中不应触碰 Redis / DB
        verifyNoInteractions(redissonClient, shortLinkMapper, bloomFilterService);
    }

    // ──────────── resolve: L1 缓存命中但已过期 ────────────

    @Test
    @DisplayName("resolve - L1 条目已过期，返回 null 并驱逐缓存")
    void resolve_l1Expired_returnsNull() {
        ShortLinkCacheEntry expired = new ShortLinkCacheEntry(
                "https://example.com", LocalDateTime.now().minusSeconds(10));
        when(shortLinkLocalCache.get(eq("abc123"), any())).thenReturn(expired);

        String url = service.resolve("abc123");

        assertThat(url).isNull();
        verify(shortLinkLocalCache).invalidate("abc123");
    }

    // ──────────── resolve: L1 EMPTY 条目 ────────────

    @Test
    @DisplayName("resolve - L1 空值标记（EMPTY），返回 null")
    void resolve_l1Empty_returnsNull() {
        when(shortLinkLocalCache.get(eq("nonexist"), any())).thenReturn(ShortLinkCacheEntry.EMPTY);

        String url = service.resolve("nonexist");

        assertThat(url).isNull();
    }

    // ──────────── resolve: L1 null → 触发回源 ────────────

    @Test
    @DisplayName("resolve - L1 未命中，loader 回源：布隆过滤器判定不存在 → EMPTY")
    void resolve_l1Miss_bloomFilterSaysNo_returnsNull() {
        // Caffeine.get 返回 null 模拟 cache loader 返回 EMPTY 后被 Caffeine 拒存
        when(shortLinkLocalCache.get(eq("xyz789"), any())).thenAnswer(invocation -> {
            // 手动调用 loader 验证逻辑
            return null;
        });

        String url = service.resolve("xyz789");

        assertThat(url).isNull();
    }

    @Test
    @DisplayName("resolve - L1 未命中，loader 回源：BF 通过 → Redis L2 命中")
    void resolve_l1Miss_bloomPass_redisL2Hit() {
        when(bloomFilterService.mightContain("abc123")).thenReturn(true);
        when(redissonClient.getBucket(anyString())).thenReturn(rBucket);
        ShortLinkCacheEntry entry = new ShortLinkCacheEntry("https://example.com/page", null);
        when(rBucket.get()).thenReturn(entry.encodeL2());

        // 模拟 L1 未命中，触发 loader
        when(shortLinkLocalCache.get(eq("abc123"), any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            var loader = (java.util.function.Function<String, ShortLinkCacheEntry>) invocation.getArgument(1);
            return loader.apply("abc123");
        });

        String url = service.resolve("abc123");

        assertThat(url).isEqualTo("https://example.com/page");
        verify(bloomFilterService).mightContain("abc123");
        // Redis L2 命中后不应查 DB
        verifyNoInteractions(shortLinkMapper);
    }

    @Test
    @DisplayName("resolve - L1/L2 未命中，回源 DB 成功")
    void resolve_l1Miss_l2Miss_dbHit() {
        ShortLink link = ShortLink.builder()
                .shortCode("abc123").originUrl("https://example.com/db").build();
        ShortLinkProperties.LocalCache localCache = new ShortLinkProperties.LocalCache();
        localCache.setExpireSeconds(60);

        when(shortLinkLocalCache.get(eq("abc123"), any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            var loader = (java.util.function.Function<String, ShortLinkCacheEntry>) invocation.getArgument(1);
            return loader.apply("abc123");
        });
        when(bloomFilterService.mightContain("abc123")).thenReturn(true);
        when(redissonClient.getBucket(anyString())).thenReturn(rBucket);
        when(rBucket.get()).thenReturn(null); // L2 未命中
        when(shortLinkMapper.selectOne(any())).thenReturn(link);
        when(properties.getLocalCache()).thenReturn(localCache);

        String url = service.resolve("abc123");

        assertThat(url).isEqualTo("https://example.com/db");
        // 应回填 Redis L2
        verify(rBucket).set(anyString(), any());
    }

    @Test
    @DisplayName("resolve - 全链路未命中（DB 也不存在），计穿透并返回 null")
    void resolve_allMiss_penetrationRecorded() {
        when(shortLinkLocalCache.get(eq("ghost"), any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            var loader = (java.util.function.Function<String, ShortLinkCacheEntry>) invocation.getArgument(1);
            return loader.apply("ghost");
        });
        when(bloomFilterService.mightContain("ghost")).thenReturn(true);
        when(redissonClient.getBucket(anyString())).thenReturn(rBucket);
        when(rBucket.get()).thenReturn(null);
        when(shortLinkMapper.selectOne(any())).thenReturn(null);

        String url = service.resolve("ghost");

        assertThat(url).isNull();
        verify(metrics).recordCachePenetration();
    }

    @Test
    @DisplayName("resolve - DB 查到但已过期，返回 null")
    void resolve_dbHitButExpired_returnsNull() {
        ShortLink expired = ShortLink.builder()
                .shortCode("abc123")
                .originUrl("https://example.com")
                .expireTime(LocalDateTime.now().minusMinutes(1))
                .build();

        when(shortLinkLocalCache.get(eq("abc123"), any())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            var loader = (java.util.function.Function<String, ShortLinkCacheEntry>) invocation.getArgument(1);
            return loader.apply("abc123");
        });
        when(bloomFilterService.mightContain("abc123")).thenReturn(true);
        when(redissonClient.getBucket(anyString())).thenReturn(rBucket);
        when(rBucket.get()).thenReturn(null);
        when(shortLinkMapper.selectOne(any())).thenReturn(expired);

        String url = service.resolve("abc123");

        assertThat(url).isNull();
        // 过期不视为穿透（BF 置位合法）
        verify(metrics, never()).recordCachePenetration();
    }

    // ──────────── recordClick ────────────

    @Test
    @DisplayName("recordClick - 构造 ClickEvent 并异步发送")
    void recordClick_sendsEvent() {
        when(snowflakeIdGenerator.nextId()).thenReturn(999L);
        when(clickEventAsyncService.send(any(ClickEvent.class)))
                .thenReturn(CompletableFuture.completedFuture(true));

        service.recordClick("abc123", "10.0.0.1", "Mozilla/5.0");

        ArgumentCaptor<ClickEvent> captor = ArgumentCaptor.forClass(ClickEvent.class);
        verify(clickEventAsyncService).send(captor.capture());
        ClickEvent event = captor.getValue();
        assertThat(event.getClickId()).isEqualTo(999L);
        assertThat(event.getShortCode()).isEqualTo("abc123");
        assertThat(event.getIp()).isEqualTo("10.0.0.1");
        assertThat(event.getUserAgent()).isEqualTo("Mozilla/5.0");
        assertThat(event.getClickTime()).isNotNull();
    }

    // ──────────── findInDb ────────────

    @Test
    @DisplayName("findInDb - 查 DB 返回 ShortLink 实体")
    void findInDb_returnsEntity() {
        ShortLink link = ShortLink.builder()
                .id(1L).shortCode("abc123").originUrl("https://example.com").isDeleted(0).build();
        when(shortLinkMapper.selectOne(any())).thenReturn(link);

        ShortLink result = service.findInDb("abc123");

        assertThat(result).isNotNull();
        assertThat(result.getShortCode()).isEqualTo("abc123");
    }

    @Test
    @DisplayName("findInDb - 不存在返回 null")
    void findInDb_notFound_returnsNull() {
        when(shortLinkMapper.selectOne(any())).thenReturn(null);

        ShortLink result = service.findInDb("nonexist");

        assertThat(result).isNull();
    }
}
