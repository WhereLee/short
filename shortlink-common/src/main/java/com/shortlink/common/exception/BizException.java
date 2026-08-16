package com.shortlink.common.exception;

import com.shortlink.common.model.ErrorCode;
import lombok.Getter;

/**
 * 业务异常。Service 层只抛该异常，由全局异常处理器统一转换为 {@code Result} 响应。
 */
@Getter
public class BizException extends RuntimeException {

    private final ErrorCode errorCode;

    public BizException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }

    public BizException(ErrorCode errorCode, String detail) {
        super(detail);
        this.errorCode = errorCode;
    }
}
