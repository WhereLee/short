package com.shortlink.infra.redis;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * 分布式令牌桶限流器（Redis + Lua）。
 *
 * <p>Lua 脚本保证"检查 + 扣减"原子性（单线程执行），多实例部署下限流全局一致。</p>
 * <p>算法：令牌以 {@code refillRate} 个/秒匀速填充，桶容量 {@code capacity} 封顶，
 * 突发流量允许消费桶内积攒的令牌（burst）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LuaRateLimiter {

    private static final String TOKEN_BUCKET_LUA = """
            local bucket = redis.call('HMGET', KEYS[1], 'tokens', 'last_refill')
            local capacity = tonumber(ARGV[1])
            local refill_rate = tonumber(ARGV[2])
            local requested = tonumber(ARGV[3])
            local now = redis.call('TIME')
            local now_ms = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
            local tokens = tonumber(bucket[1])
            local last_refill = tonumber(bucket[2])
            if tokens == nil then
              tokens = capacity
              last_refill = now_ms
            end
            local elapsed = math.max(0, now_ms - last_refill)
            tokens = math.min(capacity, tokens + elapsed * refill_rate / 1000)
            local allowed = 0
            if tokens >= requested then
              allowed = 1
              tokens = tokens - requested
            end
            redis.call('HMSET', KEYS[1], 'tokens', tokens, 'last_refill', now_ms)
            redis.call('PEXPIRE', KEYS[1], 60000)
            return allowed
            """;

    private final RedissonClient redissonClient;

    /** 拒绝计数（观测用） */
    private final LongAdder rejectedTotal = new LongAdder();

    /**
     * 尝试获取 {@code requested} 个令牌。
     *
     * @param bucketKey       桶 key（不同接口用不同桶）
     * @param refillPerSecond 每秒补充令牌数（稳态 QPS 上限）
     * @param capacity        桶容量（允许的突发上限）
     * @param requested       本次请求令牌数（通常 1）
     * @return true=放行；false=限流拒绝（调用方应返回 429）
     */
    public boolean tryAcquire(String bucketKey, long refillPerSecond, long capacity, long requested) {
        // 注意：Redisson 默认 codec 为 Kryo5（二进制），Lua 脚本参数必须显式用 StringCodec，
        // 否则 tonumber(ARGV[i]) 收到二进制乱码返回 nil（经典踩坑）
        RScript script = redissonClient.getScript(StringCodec.INSTANCE);
        Object result = script.eval(
                RScript.Mode.READ_WRITE,
                TOKEN_BUCKET_LUA,
                RScript.ReturnType.VALUE,
                List.of(bucketKey),
                String.valueOf(capacity), String.valueOf(refillPerSecond), String.valueOf(requested));
        boolean allowed = result instanceof Number number && number.longValue() == 1L;
        if (!allowed) {
            rejectedTotal.increment();
        }
        return allowed;
    }

    public long getRejectedTotal() {
        return rejectedTotal.sum();
    }
}
