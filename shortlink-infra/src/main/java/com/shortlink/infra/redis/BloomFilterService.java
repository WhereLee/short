package com.shortlink.infra.redis;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.shortlink.domain.entity.ShortLink;
import com.shortlink.infra.config.ShortLinkProperties;
import com.shortlink.infra.mapper.ShortLinkMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * 布隆过滤器服务（Redisson RBloomFilter）。
 *
 * <p>职责边界：只用于读链路"防穿透"（判定短码是否一定不存在），
 * 不承担"去重"职责（BF 存在误判率，去重由 MySQL 唯一索引负责）。</p>
 *
 * <p>写入路径：短链落库成功后必须<b>同步置位</b>。异步置位会让新短码在窗口期内
 * 被读链路误拦截（业务不可用），这是常见实现错误。</p>
 *
 * <p>自愈：启动时若 Redis 中的 BF 不存在（宕机数据丢失），自动从 MySQL 全量重建
 * （RBatch pipeline），保证 Redis 数据丢失后平台可自恢复。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BloomFilterService {

    private static final int REBUILD_PAGE_SIZE = 2000;

    private final RedissonClient redissonClient;
    private final ShortLinkProperties properties;
    private final ShortLinkMapper shortLinkMapper;
    private final StringRedisTemplate stringRedisTemplate;

    private RBloomFilter<String> bloomFilter;

    /** contains 判定次数（观测用） */
    private final LongAdder containsTotal = new LongAdder();
    /** contains 判定"可能存在"次数（观测用） */
    private final LongAdder containsPass = new LongAdder();

    @PostConstruct
    public void init() {
        ShortLinkProperties.BloomFilter config = properties.getBloomFilter();
        this.bloomFilter = redissonClient.getBloomFilter(RedisKeys.BLOOM_FILTER);
        boolean initialized = bloomFilter.tryInit(config.getExpectedInsertions(), config.getFalseProbability());
        log.info("bloom filter initialized: key={}, firstInit={}, expectedInsertions={}, falseProbability={}",
                RedisKeys.BLOOM_FILTER, initialized, config.getExpectedInsertions(), config.getFalseProbability());
        if (initialized) {
            // tryInit 成功 = Redis 中不存在该 BF（数据丢失/首次部署）→ 从 MySQL 重建
            rebuildFromDb();
        }
    }

    private void rebuildFromDb() {
        long start = System.currentTimeMillis();
        long total = shortLinkMapper.selectCount(null);
        if (total == 0) {
            log.info("bloom filter rebuild skipped: db empty");
            return;
        }
        // 注：Redisson RBatch 不支持 BloomFilter，重建走逐条 add（仅首次/数据丢失时发生）
        long loaded = 0;
        for (long offset = 0; offset < total; offset += REBUILD_PAGE_SIZE) {
            List<ShortLink> page = shortLinkMapper.selectList(
                    Wrappers.<ShortLink>lambdaQuery()
                            .select(ShortLink::getId, ShortLink::getShortCode)
                            .last("LIMIT " + offset + ", " + REBUILD_PAGE_SIZE));
            for (ShortLink link : page) {
                bloomFilter.add(link.getShortCode());
                loaded++;
            }
        }
        log.warn("bloom filter rebuilt from db: entries={}, costMs={}", loaded, System.currentTimeMillis() - start);
    }

    public void add(String shortCode) {
        bloomFilter.add(shortCode);
    }

    /**
     * 定时重建：清除已删除/已过期短码的残留置位（BF 不支持删除，只能整体重建）。
     *
     * <p>方案：临时 key 全量构建活跃短码 → RENAME 原子替换正式 key，
     * 重建期间读链路照常命中旧 BF，零不可用窗口（区别于启动自愈的 in-place 重建）。
     * 窗口期内新创建的短链在替换后补置位，避免丢失。</p>
     */
    public synchronized void scheduledRebuild() {
        long start = System.currentTimeMillis();
        String tempKey = RedisKeys.BLOOM_FILTER + ":rebuild";
        // 重建起点快照（按时间而非 id：雪花 id 非单调递增，不能做 keyset 分页）
        java.time.LocalDateTime rebuildStart = java.time.LocalDateTime.now();

        RBloomFilter<String> temp = redissonClient.getBloomFilter(tempKey);
        temp.delete(); // 清理上次未完成的残留
        ShortLinkProperties.BloomFilter config = properties.getBloomFilter();
        temp.tryInit(config.getExpectedInsertions(), config.getFalseProbability());

        long loaded = 0;
        for (long offset = 0; ; offset += REBUILD_PAGE_SIZE) {
            List<ShortLink> page = shortLinkMapper.selectList(
                    Wrappers.<ShortLink>lambdaQuery()
                            .select(ShortLink::getShortCode)
                            .eq(ShortLink::getIsDeleted, 0)
                            .and(w -> w.isNull(ShortLink::getExpireTime)
                                    .or().gt(ShortLink::getExpireTime, rebuildStart))
                            .last("LIMIT " + offset + ", " + REBUILD_PAGE_SIZE));
            if (page.isEmpty()) {
                break;
            }
            for (ShortLink link : page) {
                temp.add(link.getShortCode());
            }
            loaded += page.size();
        }

        // RENAME 原子替换（覆盖旧 key），Java 侧 bloomFilter 引用按 key 名操作，无需重绑定
        stringRedisTemplate.rename(tempKey, RedisKeys.BLOOM_FILTER);

        // 补齐重建窗口期内新创建的短链（创建时置位在旧 BF，已被替换丢弃）
        int patched = 0;
        for (ShortLink link : shortLinkMapper.selectList(
                Wrappers.<ShortLink>lambdaQuery()
                        .select(ShortLink::getShortCode)
                        .ge(ShortLink::getCreateTime, rebuildStart)
                        .eq(ShortLink::getIsDeleted, 0))) {
            bloomFilter.add(link.getShortCode());
            patched++;
        }
        log.info("bloom filter scheduled rebuild done: entries={}, patched={}, costMs={}",
                loaded, patched, System.currentTimeMillis() - start);
    }

    /**
     * 判定短码是否"可能存在"。
     *
     * @return true=可能存在（需继续查缓存/DB）；false=一定不存在（可直接 404，防穿透）
     */
    public boolean mightContain(String shortCode) {
        containsTotal.increment();
        boolean pass = bloomFilter.contains(shortCode);
        if (pass) {
            containsPass.increment();
        }
        return pass;
    }

    /** BF 判定通过率（判"可能存在"占全部判定的比例），用于命中率指标与告警 */
    public double passRate() {
        long total = containsTotal.sum();
        return total == 0 ? 1.0 : (double) containsPass.sum() / total;
    }

    public long getContainsTotal() {
        return containsTotal.sum();
    }

    public long getContainsPass() {
        return containsPass.sum();
    }
}
