package com.shortlink.common.util;

/**
 * 雪花算法 ID 生成器（Twitter Snowflake 标准 64 位结构）。
 *
 * <pre>
 * +-----------+----------------------+---------------+------------+------------+
 * | 1 bit 保留 | 41 bit 毫秒时间戳      | 5 bit 数据中心 | 5 bit 机器 | 12 bit 序列 |
 * +-----------+----------------------+---------------+------------+------------+
 * </pre>
 *
 * 设计要点：
 * <ul>
 *   <li>时间戳使用自定义纪元（2024-01-01），41 bit 可用约 69 年</li>
 *   <li>时钟回拨：超过容忍阈值直接抛异常（拒绝服务优于产生重复 ID）</li>
 *   <li>{@link SystemClock} 惰性缓存时间戳，避免高并发下频繁系统调用</li>
 * </ul>
 */
public class SnowflakeIdGenerator {

    /** 自定义纪元：2024-01-01T00:00:00Z */
    private static final long EPOCH = 1704067200000L;

    private static final long WORKER_ID_BITS = 5L;
    private static final long DATA_CENTER_ID_BITS = 5L;
    private static final long SEQUENCE_BITS = 12L;

    private static final long MAX_WORKER_ID = ~(-1L << WORKER_ID_BITS);
    private static final long MAX_DATA_CENTER_ID = ~(-1L << DATA_CENTER_ID_BITS);
    private static final long SEQUENCE_MASK = ~(-1L << SEQUENCE_BITS);

    private static final long WORKER_ID_SHIFT = SEQUENCE_BITS;
    private static final long DATA_CENTER_ID_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS;
    private static final long TIMESTAMP_SHIFT = SEQUENCE_BITS + WORKER_ID_BITS + DATA_CENTER_ID_BITS;

    /** 允许的最大时钟回拨毫秒数 */
    private static final long MAX_BACKWARD_MS = 5L;

    private final long workerId;
    private final long dataCenterId;

    private long sequence = 0L;
    private long lastTimestamp = -1L;

    public SnowflakeIdGenerator(long dataCenterId, long workerId) {
        if (dataCenterId > MAX_DATA_CENTER_ID || dataCenterId < 0) {
            throw new IllegalArgumentException("dataCenterId must be in [0, " + MAX_DATA_CENTER_ID + "]");
        }
        if (workerId > MAX_WORKER_ID || workerId < 0) {
            throw new IllegalArgumentException("workerId must be in [0, " + MAX_WORKER_ID + "]");
        }
        this.dataCenterId = dataCenterId;
        this.workerId = workerId;
    }

    public synchronized long nextId() {
        long timestamp = SystemClock.now();

        if (timestamp < lastTimestamp) {
            long backward = lastTimestamp - timestamp;
            if (backward > MAX_BACKWARD_MS) {
                throw new IllegalStateException(
                        "Clock moved backwards by " + backward + "ms, refuse to generate id to avoid duplication");
            }
            // 轻微回拨：沿用上一时间戳，依赖序列号段区分
            timestamp = lastTimestamp;
        }

        if (timestamp == lastTimestamp) {
            sequence = (sequence + 1) & SEQUENCE_MASK;
            if (sequence == 0) {
                // 本毫秒序列耗尽，自旋等待下一毫秒
                timestamp = untilNextMillis(lastTimestamp);
            }
        } else {
            sequence = 0L;
        }

        lastTimestamp = timestamp;
        return ((timestamp - EPOCH) << TIMESTAMP_SHIFT)
                | (dataCenterId << DATA_CENTER_ID_SHIFT)
                | (workerId << WORKER_ID_SHIFT)
                | sequence;
    }

    private long untilNextMillis(long last) {
        long timestamp = SystemClock.now();
        while (timestamp <= last) {
            timestamp = SystemClock.now();
        }
        return timestamp;
    }

    /**
     * 惰性时钟：{@code now()} 调用间隔小于 1ms 时直接返回缓存值，
     * 减少 {@link System#currentTimeMillis()} 的高频系统调用开销。
     */
    static final class SystemClock {
        private static volatile long cached = System.currentTimeMillis();
        private static final long PERIOD_NS = 1_000_000L; // 1ms

        private SystemClock() {
        }

        static long now() {
            long current = System.nanoTime() / PERIOD_NS;
            if (current != cached) {
                cached = current;
            }
            return cached;
        }
    }
}
