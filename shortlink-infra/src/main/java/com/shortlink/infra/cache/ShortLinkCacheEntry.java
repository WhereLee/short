package com.shortlink.infra.cache;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;

/**
 * 短链缓存条目（L1/L2 通用值类型）。
 *
 * <p>携带过期时间是为了让缓存 TTL 与业务过期时间对齐：带 expireTime 的条目
 * 在 L1 由 Caffeine {@code Expiry} 按剩余有效期封顶，在 L2 以 TTL 封顶，
 * 保证"链接过期即不可解析"，无需等缓存自然失效。</p>
 *
 * <p>L2 编码格式：{@code <expireEpochSecond>|<url>}，0 表示永不过期。
 * '|' 不会出现在合法 URL 中（{@code UrlUtils.isValidHttpUrl} 的 URI 解析会拒绝），分隔安全。</p>
 */
public record ShortLinkCacheEntry(String url, LocalDateTime expireTime) {

    /** 空值标记条目：确认不存在（防穿透风暴），url 为 null */
    public static final ShortLinkCacheEntry EMPTY = new ShortLinkCacheEntry(null, null);

    public boolean isEmpty() {
        return url == null;
    }

    /** 业务层面是否已过期（与缓存 TTL 无关，兜底判定用） */
    public boolean isExpired() {
        return expireTime != null && !LocalDateTime.now().isBefore(expireTime);
    }

    /** 计算实际可用 TTL 秒数：默认 TTL 与剩余有效期取小（无过期时间则取默认） */
    public static long ttlSeconds(LocalDateTime expireTime, long defaultSeconds) {
        if (expireTime == null) {
            return defaultSeconds;
        }
        long remain = Duration.between(LocalDateTime.now(), expireTime).toSeconds();
        return Math.max(0, Math.min(defaultSeconds, remain));
    }

    /** L2 序列化：{@code <expireEpochSecond>|<url>} */
    public String encodeL2() {
        long epoch = expireTime == null ? 0
                : expireTime.atZone(ZoneId.systemDefault()).toEpochSecond();
        return epoch + "|" + url;
    }

    /** L2 反序列化；格式非法时返回空值标记（防御性处理，宁可 404 不脏数据） */
    public static ShortLinkCacheEntry decodeL2(String raw) {
        if (raw == null) {
            return null;
        }
        int sep = raw.indexOf('|');
        if (sep <= 0 || sep == raw.length() - 1) {
            return EMPTY;
        }
        try {
            long epoch = Long.parseLong(raw.substring(0, sep));
            LocalDateTime expire = epoch == 0 ? null
                    : LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(epoch), ZoneId.systemDefault());
            return new ShortLinkCacheEntry(raw.substring(sep + 1), expire);
        } catch (NumberFormatException e) {
            return EMPTY;
        }
    }
}
