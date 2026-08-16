package com.shortlink.infra.seed;

import com.baomidou.mybatisplus.extension.toolkit.Db;
import com.shortlink.common.util.Base62;
import com.shortlink.common.util.Md5Utils;
import com.shortlink.common.util.SnowflakeIdGenerator;
import com.shortlink.domain.entity.ShortLink;
import com.shortlink.infra.config.ShortLinkProperties;
import com.shortlink.infra.mapper.ShortLinkMapper;
import com.shortlink.infra.redis.BloomFilterService;
import com.shortlink.infra.redis.RedisKeys;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 数据预置器（仅 dev）：启动时向 MySQL / 布隆过滤器 / Redis 预置模拟短链，
 * 使读压测开箱即用，无需先调接口灌数据。
 *
 * <p>幂等：已存在数量达到目标则跳过。prod 环境应通过
 * {@code shortlink.data-seed.enabled=false} 关闭。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataSeeder implements ApplicationRunner {

    private static final int BATCH_SIZE = 500;

    private final ShortLinkProperties properties;
    private final ShortLinkMapper shortLinkMapper;
    private final BloomFilterService bloomFilterService;
    private final SnowflakeIdGenerator snowflakeIdGenerator;
    private final StringRedisTemplate stringRedisTemplate;

    @Override
    public void run(ApplicationArguments args) {
        ShortLinkProperties.DataSeed seed = properties.getDataSeed();
        if (!seed.isEnabled()) {
            log.info("data seed disabled, skip");
            return;
        }
        long existing = shortLinkMapper.selectCount(null);
        if (existing >= seed.getCount()) {
            log.info("data seed skipped, existing {} >= target {}", existing, seed.getCount());
            return;
        }
        long toCreate = seed.getCount() - existing;
        log.info("data seed start: existing={}, toCreate={}", existing, toCreate);

        long start = System.currentTimeMillis();
        List<ShortLink> batch = new ArrayList<>(BATCH_SIZE);
        long created = 0;
        while (created < toCreate) {
            long id = snowflakeIdGenerator.nextId();
            String code = Base62.encode(id);
            String url = "https://example.com/seed/" + code;
            batch.add(ShortLink.builder()
                    .id(id)
                    .shortCode(code)
                    .urlHash(Md5Utils.md5Hex(url))
                    .originUrl(url)
                    .build());
            bloomFilterService.add(code);
            created++;
            if (batch.size() == BATCH_SIZE || created == toCreate) {
                Db.saveBatch(batch, BATCH_SIZE);
                // 批量预置 Redis（pipeline 减少 RTT）
                stringRedisTemplate.executePipelined((RedisCallback<Object>) connection -> {
                    for (ShortLink link : batch) {
                        connection.stringCommands().set(
                                RedisKeys.shortLinkKey(link.getShortCode()).getBytes(),
                                link.getOriginUrl().getBytes());
                    }
                    return null;
                });
                batch.clear();
            }
        }
        long cost = System.currentTimeMillis() - start;
        log.info("data seed done: created={}, costMs={}", created, cost);
    }
}
