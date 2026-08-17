package com.shortlink.infra.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 业务配置属性（前缀 {@code shortlink}）。
 * 全部阈值/参数配置化，禁止硬编码；面试演示时可动态修改并热观察指标变化。
 */
@Data
@ConfigurationProperties(prefix = "shortlink")
public class ShortLinkProperties {

    /** 雪花算法节点配置 */
    private Snowflake snowflake = new Snowflake();

    /** 分布式令牌桶限流 */
    private RateLimit rateLimit = new RateLimit();

    /** 布隆过滤器 */
    private BloomFilter bloomFilter = new BloomFilter();

    /** 慢调用阈值（毫秒） */
    private SlowCall slowCall = new SlowCall();

    /** 点击事件异步线程池 */
    private ClickPool clickPool = new ClickPool();

    /** Stream 消费 */
    private Stream stream = new Stream();

    /** 本地缓存（Caffeine） */
    private LocalCache localCache = new LocalCache();

    /** dev 环境数据预置 */
    private DataSeed dataSeed = new DataSeed();

    /** 短链对外访问基址（拼接 shortUrl 用） */
    private String baseUrl = "http://localhost:8081";

    /**
     * 是否按长链去重（同一长链复用已生成的短码）。
     * 关闭后每次创建生成新码：代价是存储冗余，收益是点击统计归属清晰、链接所有权明确。
     */
    private boolean dedupByUrl = true;

    @Data
    public static class Snowflake {
        /** 数据中心 ID [0, 31] */
        private long dataCenterId = 1;
        /** 机器 ID [0, 31] */
        private long workerId = 1;
    }

    @Data
    public static class RateLimit {
        /** 写接口（生成短链）每秒配额 */
        private long writePerSecond = 1000;
        /** 读接口（重定向）每秒配额 */
        private long readPerSecond = 10000;
        /** 令牌桶容量 = 配额 x 该倍数 */
        private long burstMultiplier = 2;
        /** 是否启用限流 */
        private boolean enabled = true;
    }

    @Data
    public static class BloomFilter {
        /** 预计插入量（决定位数组大小，按预估短链总量设置） */
        private long expectedInsertions = 10_000_000;
        /** 误判率（越低占用内存越大，防穿透场景 0.01 足够） */
        private double falseProbability = 0.01;
        /** 定时重建（清除已删除/已过期短码的残留置位，BF 不支持删除） */
        private Rebuild rebuild = new Rebuild();
    }

    @Data
    public static class Rebuild {
        /** 是否启用定时重建 */
        private boolean enabled = true;
        /** 重建 cron（默认每天凌晨3点低峰期） */
        private String cron = "0 0 3 * * *";
    }

    @Data
    public static class SlowCall {
        /** 读链路慢调用阈值（毫秒） */
        private long readThresholdMs = 50;
        /** 写链路慢调用阈值（毫秒） */
        private long writeThresholdMs = 20;
        /** 是否输出慢调用入参明细（生产环境建议关闭，避免日志刷屏与敏感信息泄露） */
        private boolean logDetailArgs = true;
    }

    @Data
    public static class ClickPool {
        private int corePoolSize = 4;
        private int maxPoolSize = 8;
        private int queueCapacity = 10000;
        private String threadNamePrefix = "click-async-";
    }

    @Data
    public static class LocalCache {
        /** 短码缓存过期秒数（Caffeine L1） */
        private long expireSeconds = 60;
        /** 最大缓存条数 */
        private long maximumSize = 100_000;
    }

    @Data
    public static class Stream {
        /** 消费者线程数（独立消费 pending，可并发） */
        private int consumerThreads = 2;
        /** 每批拉取消息数 */
        private int batchSize = 100;
        /** 阻塞读超时（毫秒） */
        private long pollTimeoutMs = 2000;
        /** 消息最大重试次数（超过后进死信队列） */
        private int maxRetry = 3;
        /** pending 消息 idle 超过该毫秒数才被重新 claim */
        private long claimIdleMs = 30_000;
        /** 滑动窗口长度（秒） */
        private int windowSeconds = 60;
        /** TopK 快照发布周期（毫秒） */
        private long topKPublishIntervalMs = 60_000;
        /** TopK 保留数量 */
        private int topKSize = 10;
    }

    @Data
    public static class DataSeed {
        /** 是否在 dev 环境预置模拟短链数据 */
        private boolean enabled = true;
        /** 预置条数 */
        private int count = 10000;
    }
}
