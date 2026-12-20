package org.lazy.oss.data.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

/** IPC 一帧请求的响应；成功时只有 data，失败时只有 error。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record IpcResponse(long id, boolean ok, Object data, IpcError error) {

    public static IpcResponse success(long id, Object data) {
        return new IpcResponse(id, true, data, null);
    }

    public static IpcResponse failure(long id, String code, String message) {
        return new IpcResponse(id, false, null, new IpcError(code, message));
    }
}
