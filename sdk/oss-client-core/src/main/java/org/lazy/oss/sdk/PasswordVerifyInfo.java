package org.lazy.oss.sdk;

/** 当前账号口令校验结果。 */
public record PasswordVerifyInfo(boolean valid, String message) {
}
