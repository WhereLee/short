package com.shortlink.stream.window;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * 滑动窗口计数器（环形秒桶）。
 *
 * <p>设计：{@code windowSeconds} 个秒桶组成环形数组，事件按业务时间戳定位桶，
 * O(1) 更新；快照时聚合全部有效桶得到窗口内每个短链的点击总数。</p>
 *
 * <p>与 HashedWheelTimer 的区别：时间轮是<b>定时器</b>（触发延迟任务），
 * 环形桶是<b>统计器</b>（窗口聚合），两者解决不同问题，不可混用。</p>
 *
 * <p>并发模型：桶 epoch 用 CAS 抢占（多个消费者线程同时遇到过期桶时，
 * 抢到者负责重置；CAS 失败说明他人已重置完成，直接使用新桶）。
 * 桶引用用 {@link AtomicReferenceArray} 保证跨线程可见性。</p>
 */
public class SlidingWindowRingBuffer {

    private final int windowSeconds;
    private final AtomicLongArray bucketEpochs;
    private final AtomicReferenceArray<ConcurrentHashMap<String, AtomicLong>> buckets;

    public SlidingWindowRingBuffer(int windowSeconds) {
        if (windowSeconds < 1 || windowSeconds > 3600) {
            throw new IllegalArgumentException("windowSeconds must be in [1, 3600]");
        }
        this.windowSeconds = windowSeconds;
        this.bucketEpochs = new AtomicLongArray(windowSeconds);
        this.buckets = new AtomicReferenceArray<>(windowSeconds);
        for (int i = 0; i < windowSeconds; i++) {
            buckets.set(i, new ConcurrentHashMap<>());
        }
    }

    /** 记录一次事件（按业务时间戳定位秒桶） */
    public void record(String shortCode, long epochSecond) {
        int idx = (int) Math.floorMod(epochSecond, windowSeconds);
        long expected = bucketEpochs.get(idx);
        if (expected != epochSecond) {
            if (bucketEpochs.compareAndSet(idx, expected, epochSecond)) {
                buckets.set(idx, new ConcurrentHashMap<>());
            }
        }
        buckets.get(idx).computeIfAbsent(shortCode, k -> new AtomicLong()).incrementAndGet();
    }

    /**
     * 聚合窗口内所有有效桶，返回每个短链的总计数。
     * 过期桶（epoch 早于窗口下界）不参与聚合，并顺手重置。
     */
    public Map<String, Long> snapshot(long nowEpochSecond) {
        Map<String, Long> result = new HashMap<>();
        long oldest = nowEpochSecond - windowSeconds + 1;
        for (int i = 0; i < windowSeconds; i++) {
            long epoch = bucketEpochs.get(i);
            if (epoch >= oldest && epoch <= nowEpochSecond) {
                for (Map.Entry<String, AtomicLong> entry : buckets.get(i).entrySet()) {
                    result.merge(entry.getKey(), entry.getValue().get(), Long::sum);
                }
            } else if (epoch != 0 && epoch < oldest) {
                if (bucketEpochs.compareAndSet(i, epoch, 0)) {
                    buckets.set(i, new ConcurrentHashMap<>());
                }
            }
        }
        return result;
    }

    public int getWindowSeconds() {
        return windowSeconds;
    }
}
