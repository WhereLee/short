package com.shortlink.stream.window;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SlidingWindowRingBufferTest {

    @Test
    @DisplayName("同一秒内多次记录正确聚合")
    void aggregateSameBucket() {
        SlidingWindowRingBuffer buffer = new SlidingWindowRingBuffer(60);
        long now = 1_700_000_000L;
        buffer.record("codeA", now);
        buffer.record("codeA", now);
        buffer.record("codeB", now);

        Map<String, Long> snapshot = buffer.snapshot(now);
        assertThat(snapshot).containsEntry("codeA", 2L).containsEntry("codeB", 1L);
    }

    @Test
    @DisplayName("跨桶记录聚合，且窗口外数据被忽略")
    void windowBoundary() {
        SlidingWindowRingBuffer buffer = new SlidingWindowRingBuffer(60);
        long now = 1_700_000_000L;
        buffer.record("codeA", now - 30);  // 窗口内（30 秒前）
        buffer.record("codeA", now);       // 当前
        buffer.record("codeB", now - 59);  // 窗口边界内
        buffer.record("codeOld", now - 61); // 窗口外（应被忽略）

        Map<String, Long> snapshot = buffer.snapshot(now);
        assertThat(snapshot).containsEntry("codeA", 2L).containsEntry("codeB", 1L);
        assertThat(snapshot).doesNotContainKey("codeOld");
    }

    @Test
    @DisplayName("环形覆盖：新秒数复用旧桶位置时旧数据被重置")
    void ringOverwrite() {
        SlidingWindowRingBuffer buffer = new SlidingWindowRingBuffer(60);
        long t1 = 1_700_000_000L;
        buffer.record("codeA", t1);
        // 60 秒后同一桶位被复用，旧计数必须被重置
        long t2 = t1 + 60;
        buffer.record("codeB", t2);

        Map<String, Long> snapshot = buffer.snapshot(t2);
        assertThat(snapshot).containsEntry("codeB", 1L);
        assertThat(snapshot).doesNotContainKey("codeA");
    }

    @Test
    @DisplayName("窗口大小非法参数拒绝")
    void invalidWindow() {
        assertThatThrownBy(() -> new SlidingWindowRingBuffer(0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
