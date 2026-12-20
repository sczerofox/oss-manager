package org.lazy.oss.common;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 统一响应信封：{"ok":true,"data":{…}} / {"ok":false,"error":{"code","message"}}。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse(boolean ok, Object data, ApiError error) {

    public static ApiResponse ok(Object data) {
        return new ApiResponse(true, data, null);
    }

    public static ApiResponse error(String code, String message) {
        return new ApiResponse(false, null, new ApiError(code, message));
    }

    public record ApiError(String code, String message) {
    }
}
