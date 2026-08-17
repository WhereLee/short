package com.shortlink.service.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 创建短链命令（入参 DTO）。
 *
 * @param originUrl     必填，长度上限防超长 URL 攻击
 * @param expireSeconds 可选，过期秒数（不传/NULL = 永不过期）
 * @param customCode    可选，自定义短码（4-12 位 Base62 字符；占用冲突返回 409）
 */
public record CreateShortLinkCommand(
        @NotBlank(message = "originUrl 不能为空")
        @Size(max = 2048, message = "链接长度不能超过 2048 字符")
        String originUrl,
        @Min(value = 1, message = "expireSeconds 必须大于 0")
        Long expireSeconds,
        @Size(min = 4, max = 12, message = "自定义短码长度需 4-12 位")
        String customCode
) {
}
