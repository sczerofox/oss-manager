package org.lazy.oss.exception;

import org.lazy.oss.common.error.ErrorCode;

/** 业务异常：只带稳定错误码和可直接展示的消息，HTTP 状态由错误码决定。 */
public class BizException extends RuntimeException {

    private final ErrorCode code;

    public BizException(ErrorCode code) {
        this(code, code.message());
    }

    public BizException(ErrorCode code, String message) {
        super(message == null || message.isBlank() ? code.message() : message);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }
}
