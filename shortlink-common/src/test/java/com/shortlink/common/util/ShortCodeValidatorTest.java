package com.shortlink.common.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class ShortCodeValidatorTest {

    @ParameterizedTest
    @ValueSource(strings = {"a", "Z9x", "0123456789a", "aZ0bY9"})
    @DisplayName("合法短码")
    void validCodes(String code) {
        assertThat(ShortCodeValidator.isValid(code)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "a-b", "a/b", "a.b", "a%20", "0123456789abc"})
    @DisplayName("非法短码：非 Base62 字符或超长")
    void invalidCodes(String code) {
        assertThat(ShortCodeValidator.isValid(code)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"shop", "MySale2026", "0123456789ab"})
    @DisplayName("合法自定义短码：4-12 位 Base62")
    void validCustomCodes(String code) {
        assertThat(ShortCodeValidator.isValidCustomCode(code)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "ab", "abc", "shop-1", "0123456789abc"})
    @DisplayName("非法自定义短码：过短（防抢注）或非法字符/超长")
    void invalidCustomCodes(String code) {
        assertThat(ShortCodeValidator.isValidCustomCode(code)).isFalse();
    }
}
