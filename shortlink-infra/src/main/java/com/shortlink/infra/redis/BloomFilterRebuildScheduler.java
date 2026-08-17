package com.shortlink.infra.redis;

import com.shortlink.infra.config.ShortLinkProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 布隆过滤器定时重建调度器。
 *
 * <p>BF 不支持删除：逻辑删除/过期的短码置位永久残留，残留位会放行走"一定不存在"
 * 的判定，削弱防穿透能力。低峰期整体重建可清除残留（见 {@link BloomFilterService#scheduledRebuild()}）。</p>
 *
 * <p>cron 可配置，默认每天凌晨3点；通过 {@code shortlink.bloom-filter.rebuild.enabled} 可整体关闭。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "shortlink.bloom-filter.rebuild", name = "enabled", havingValue = "true", matchIfMissing = true)
public class BloomFilterRebuildScheduler {

    private final BloomFilterService bloomFilterService;
    private final ShortLinkProperties properties;

    @Scheduled(cron = "${shortlink.bloom-filter.rebuild.cron:0 0 3 * * *}")
    public void rebuild() {
        if (!properties.getBloomFilter().getRebuild().isEnabled()) {
            return;
        }
        log.info("bloom filter scheduled rebuild started");
        try {
            bloomFilterService.scheduledRebuild();
        } catch (Exception e) {
            // 重建失败不影响读链路（旧 BF 仍在服务），下个周期重试
            log.error("bloom filter scheduled rebuild failed: {}", e.getMessage(), e);
        }
    }
}
