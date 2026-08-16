package com.shortlink.common.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class Base62Test {

    @Test
    @DisplayName("0 编码为字符集首字符")
    void encodeZero() {
        assertThat(Base62.encode(0)).isEqualTo("0");
    }

    @ParameterizedTest
    @CsvSource({
            "1, 1",
            "61, z",
            "62, 10",
            "3844, 100"
    })
    @DisplayName("encode 边界值与进位")
    void encodeBoundary(long value, String expected) {
        assertThat(Base62.encode(value)).isEqualTo(expected);
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1, 61, 62, 3844, 123456789L, Long.MAX_VALUE})
    @DisplayName("encode/decode 往返一致")
    void roundTrip(long value) {
        assertThat(Base62.decode(Base62.encode(value))).isEqualTo(value);
    }

    @Test
    @DisplayName("雪花 ID 量级编码长度约 11 位（短码压缩效果验证）")
    void snowflakeLength() {
        SnowflakeIdGenerator generator = new SnowflakeIdGenerator(1, 1);
        long id = generator.nextId();
        String code = Base62.encode(id);
        assertThat(code).hasSizeLessThanOrEqualTo(11);
        assertThat(code).isNotEmpty();
    }

    @Test
    @DisplayName("非法字符抛异常")
    void decodeIllegalChar() {
        assertThatThrownBy(() -> Base62.decode("ab-c"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("illegal base62 character");
    }

    @Test
    @DisplayName("雪花 ID（含负值 bit pattern）按无符号语义往返一致")
    void unsignedRoundTrip() {
        long id = new SnowflakeIdGenerator(1, 1).nextId();
        String code = Base62.encode(id);
        assertThat(Base62.decode(code)).isEqualTo(id);
        // -1 的 bit pattern（全 1）也能正确往返
        assertThat(Base62.decode(Base62.encode(-1L))).isEqualTo(-1L);
    }
}
