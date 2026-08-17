package com.shortlink.common.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class UrlUtilsTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "https://example.com",
            "http://example.com/a/b?c=d",
            "https://example.com:8443/path",
            "http://localhost:8080/x"
    })
    @DisplayName("合法 http/https URL")
    void validUrls(String url) {
        assertThat(UrlUtils.isValidHttpUrl(url)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "   ",
            "ftp://example.com",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "example.com",          // 无协议
            "https://",             // 无 host
            "https:// /x"
    })
    @DisplayName("非法 URL 拒绝（危险协议/无协议/无 host）")
    void invalidUrls(String url) {
        assertThat(UrlUtils.isValidHttpUrl(url)).isFalse();
    }

    @Test
    @DisplayName("MD5 输出 32 位小写十六进制且确定")
    void md5Deterministic() {
        String hash = Md5Utils.md5Hex("https://example.com");
        assertThat(hash).hasSize(32).matches("[0-9a-f]{32}");
        assertThat(hash).isEqualTo(Md5Utils.md5Hex("https://example.com"));
    }

    @Test
    @DisplayName("extractHost 提取小写 host（含端口/路径/大写归一）")
    void extractHost() {
        assertThat(UrlUtils.extractHost("https://Example.COM/a/b")).isEqualTo("example.com");
        assertThat(UrlUtils.extractHost("http://sub.evil.com:8080/x")).isEqualTo("sub.evil.com");
        assertThat(UrlUtils.extractHost(null)).isNull();
        assertThat(UrlUtils.extractHost("not a url")).isNull();
        assertThat(UrlUtils.extractHost("https://")).isNull();
    }
}
