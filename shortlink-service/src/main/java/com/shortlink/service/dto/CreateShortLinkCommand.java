package com.shortlink.service.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 创建短链命令（入参 DTO）。校验规则：必填 + 长度上限（防超长 URL 攻击）。
 */
public record CreateShortLinkCommand(
        @NotBlank(message = "originUrl 不能为空")
        @Size(max = 2048, message = "链接长度不能超过 2048 字符")
        String originUrl
) {
}
