package com.shortlink.common.model;

import lombok.Getter;

/**
 * 业务错误码。code 区间约定：1xxx 参数/客户端错误，2xxx 业务规则（限流、不存在），9xxx 系统错误。
 * httpStatus 为对应的 HTTP 响应状态码（int 值，避免 common 层依赖 spring-web）。
 */
@Getter
public enum ErrorCode {

    PARAM_ERROR(1000, "请求参数不合法", 400),
    URL_INVALID(1001, "链接格式不合法", 400),
    URL_SSRF_BLOCKED(1003, "链接目标地址不合法（禁止内网地址）", 400),
    SHORT_CODE_NOT_FOUND(2001, "短码不存在", 404),
    RATE_LIMITED(2002, "请求过于频繁，请稍后再试", 429),
    SHORT_CODE_CONFLICT(2003, "短码冲突，请重试", 409),
    URL_BLOCKED(2004, "链接域名已被平台封禁", 403),
    UNAUTHORIZED(1002, "无效的 API Key", 401),
    SYSTEM_ERROR(9000, "系统繁忙，请稍后再试", 500);

    private final int code;
    private final String message;
    private final int httpStatus;

    ErrorCode(int code, String message, int httpStatus) {
        this.code = code;
        this.message = message;
        this.httpStatus = httpStatus;
    }
}
