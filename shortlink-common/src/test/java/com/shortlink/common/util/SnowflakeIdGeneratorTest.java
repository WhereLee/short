package com.shortlink.common.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SnowflakeIdGeneratorTest {

    @Test
    @DisplayName("单线程生成 ID 严格递增")
    void monotonicallyIncreasing() {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1, 1);
        long prev = generator.nextId();
        for (int i = 0; i < 10_000; i++) {
            long next = generator.nextId();
            assertThat(next).isGreaterThan(prev);
            prev = next;
        }
    }

    @Test
    @DisplayName("多线程并发生成 20 万 ID 无重复")
    @Execution(ExecutionMode.CONCURRENT)
    void concurrentNoDuplication() throws InterruptedException {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1, 1);
        int threads = 8;
        int perThread = 25_000;
        Set<Long> ids = new HashSet<>(threads * perThread);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch latch = new CountDownLatch(threads);

        for (int t = 0; t < threads; t++) {
            pool.submit(() -> {
                try {
                    for (int i = 0; i < perThread; i++) {
                        synchronized (ids) {
                            ids.add(generator.nextId());
                        }
                    }
                } finally {
                    latch.countDown();
                }
            });
        }
        assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        pool.shutdown();

        assertThat(ids).hasSize(threads * perThread);
    }

    @Test
    @DisplayName("参数越界校验")
    void invalidParams() {
        assertThatThrownBy(() -> new SnowflakeIdGenerator(32, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new SnowflakeIdGenerator(0, -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("不同节点生成的 ID 不同（workerId 参与位运算）")
    void differentWorkers() {
        SnowflakeIdGenerator g1 = new SnowflakeIdGenerator(1, 1);
        SnowflakeIdGenerator g2 = new SnowflakeIdGenerator(1, 2);
        assertThat(g1.nextId()).isNotEqualTo(g2.nextId());
    }
}
