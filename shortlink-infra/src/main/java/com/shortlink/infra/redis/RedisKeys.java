package com.shortlink.infra.redis;

/**
 * Redis Key 命名规范。统一前缀 + 业务域，禁止散落的魔法字符串。
 */
public final class RedisKeys {

    /** 短码 -> 原始链接 映射（String） */
    public static final String SHORT_LINK_PREFIX = "shortlink:code:";

    /** 布隆过滤器 key（Redisson RBF） */
    public static final String BLOOM_FILTER = "shortlink:bloom";

    /** 点击事件流（Redis Stream） */
    public static final String CLICK_STREAM = "click-stream";

    /** 点击事件消费组 */
    public static final String CLICK_STREAM_GROUP = "click-consumers";

    /** 死信流 */
    public static final String CLICK_STREAM_DLQ = "click-stream-dlq";

    /** 每分钟 TopK 排行榜（ZSet） */
    public static final String TOPK_MINUTE = "shortlink:top10:minute";

    /** 写接口令牌桶 key（全局默认） */
    public static final String RATE_BUCKET_WRITE = "shortlink:rate:write";

    /** 读接口令牌桶 key（全局默认） */
    public static final String RATE_BUCKET_READ = "shortlink:rate:read";

    private RedisKeys() {
    }

    public static String shortLinkKey(String shortCode) {
        return SHORT_LINK_PREFIX + shortCode;
    }

    /** 按 API Key ID 的写限流桶 key */
    public static String rateWriteKey(Long apiKeyId) {
        return "shortlink:rate:write:" + apiKeyId;
    }

    /** 按 API Key ID 的读限流桶 key */
    public static String rateReadKey(Long apiKeyId) {
        return "shortlink:rate:read:" + apiKeyId;
    }
}
