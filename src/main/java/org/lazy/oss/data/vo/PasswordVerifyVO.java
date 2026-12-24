package org.lazy.oss.data.vo;

/** 口令校验结果。 */
public record PasswordVerifyVO(boolean valid, String message) {
}
