package com.shortlink.infra.cache;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class ShortLinkCacheEntryTest {

    @Test
    @DisplayName("L2 编解码往返一致（含过期时间）")
    void l2RoundTrip() {
        LocalDateTime expire = LocalDateTime.now().plusMinutes(10).withNano(0);
        ShortLinkCacheEntry entry = new ShortLinkCacheEntry("https://example.com/a?b=c", expire);
        ShortLinkCacheEntry decoded = ShortLinkCacheEntry.decodeL2(entry.encodeL2());
        assertThat(decoded.url()).isEqualTo(entry.url());
        assertThat(decoded.expireTime()).isEqualTo(expire);
    }

    @Test
    @DisplayName("L2 编解码：永不过期条目 expireEpoch=0")
    void l2RoundTripNoExpire() {
        ShortLinkCacheEntry entry = new ShortLinkCacheEntry("https://example.com", null);
        assertThat(entry.encodeL2()).startsWith("0|");
        ShortLinkCacheEntry decoded = ShortLinkCacheEntry.decodeL2(entry.encodeL2());
        assertThat(decoded.url()).isEqualTo("https://example.com");
        assertThat(decoded.expireTime()).isNull();
        assertThat(decoded.isExpired()).isFalse();
    }

    @Test
    @DisplayName("L2 解码：非法/旧格式值返回空标记（防御性降级，不抛异常）")
    void l2DecodeInvalid() {
        assertThat(ShortLinkCacheEntry.decodeL2(null)).isNull();
        // 无分隔符（升级前的纯 URL 旧格式）→ 空标记，宁可 404 不脏数据
        assertThat(ShortLinkCacheEntry.decodeL2("https://legacy.example.com").isEmpty()).isTrue();
        assertThat(ShortLinkCacheEntry.decodeL2("abc|https://x.com").isEmpty()).isTrue();
    }

    @Test
    @DisplayName("过期判定与 TTL 封顶")
    void expiryAndTtl() {
        ShortLinkCacheEntry expired = new ShortLinkCacheEntry("u", LocalDateTime.now().minusSeconds(1));
        assertThat(expired.isExpired()).isTrue();
        assertThat(ShortLinkCacheEntry.ttlSeconds(expired.expireTime(), 120)).isZero();

        ShortLinkCacheEntry soon = new ShortLinkCacheEntry("u", LocalDateTime.now().plusSeconds(30));
        assertThat(soon.isExpired()).isFalse();
        // 剩余 30s < 默认 120s → 取小
        assertThat(ShortLinkCacheEntry.ttlSeconds(soon.expireTime(), 120)).isBetween(28L, 30L);
        // 无过期时间 → 用默认
        assertThat(ShortLinkCacheEntry.ttlSeconds(null, 120)).isEqualTo(120);
    }
}
