package com.shortlink.common.model;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * 统一响应体。所有 HTTP 接口返回该结构，前端与压测脚本按 {code, message, data} 契约处理。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record Result<T>(int code, String message, T data, long timestamp) {

    public static <T> Result<T> ok(T data) {
        return new Result<>(0, "ok", data, System.currentTimeMillis());
    }

    public static Result<Void> ok() {
        return ok(null);
    }

    public static <T> Result<T> fail(int code, String message) {
        return new Result<>(code, message, null, System.currentTimeMillis());
    }

    public static <T> Result<T> fail(ErrorCode errorCode) {
        return new Result<>(errorCode.getCode(), errorCode.getMessage(), null, System.currentTimeMillis());
    }
}
