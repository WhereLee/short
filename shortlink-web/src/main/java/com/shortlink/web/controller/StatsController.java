package com.shortlink.web.controller;

import com.shortlink.common.exception.BizException;
import com.shortlink.common.model.ErrorCode;
import com.shortlink.common.model.Result;
import com.shortlink.domain.entity.ApiKey;
import com.shortlink.infra.config.ShortLinkProperties;
import com.shortlink.infra.security.ApiKeyFilter;
import com.shortlink.infra.redis.LuaRateLimiter;
import com.shortlink.infra.redis.RedisKeys;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

/**
 * 统计查询接口：将流式聚合（环形秒桶 → TopK → ZSet）的结果对外可见化。
 * <p>数据源为 TopKPublisher 每分钟发布的 ZSet（member=shortCode，score=窗口内点击数）。</p>
 */
@RestController
@RequestMapping("/api/v1/stats")
@RequiredArgsConstructor
public class StatsController {

    private final StringRedisTemplate stringRedisTemplate;
    private final LuaRateLimiter rateLimiter;
    private final ShortLinkProperties properties;

    /** TopK 排行条目 */
    public record TopKItem(String shortCode, long count) {
    }

    /**
     * 查询当前滑动窗口 Top10 热门短链（按点击数降序）。
     */
    @GetMapping("/top10")
    public Result<List<TopKItem>> top10(HttpServletRequest request) {
        // 按 API Key 独立限流（复用读配额）
        ApiKey apiKey = (ApiKey) request.getAttribute(ApiKeyFilter.ATTR_API_KEY);
        ShortLinkProperties.RateLimit rate = properties.getRateLimit();
        if (rate.isEnabled() && apiKey != null) {
            int readQuota = apiKey.getReadQuota();
            String bucketKey = RedisKeys.rateReadKey(apiKey.getId());
            if (!rateLimiter.tryAcquire(bucketKey, readQuota,
                    (long) (readQuota * rate.getBurstMultiplier()), 1)) {
                throw new BizException(ErrorCode.RATE_LIMITED);
            }
        }

        Set<ZSetOperations.TypedTuple<String>> tuples = stringRedisTemplate.opsForZSet()
                .reverseRangeWithScores(RedisKeys.TOPK_MINUTE, 0, -1);
        List<TopKItem> items = tuples == null ? List.of() : tuples.stream()
                .filter(t -> t.getValue() != null)
                .map(t -> new TopKItem(t.getValue(),
                        t.getScore() == null ? 0L : t.getScore().longValue()))
                .toList();
        return Result.ok(items);
    }
}
