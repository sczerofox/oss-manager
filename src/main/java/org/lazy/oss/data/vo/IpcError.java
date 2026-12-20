package org.lazy.oss.data.vo;

/** IPC 错误响应中的错误体；code 复用 OSS-* 错误码。 */
public record IpcError(String code, String message) {
}
