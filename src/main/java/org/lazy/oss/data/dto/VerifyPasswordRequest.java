package org.lazy.oss.data.dto;

/** 校验当前账号口令的请求体（用于批量/危险操作前的手动口令确认）。 */
public record VerifyPasswordRequest(String password) {
}
