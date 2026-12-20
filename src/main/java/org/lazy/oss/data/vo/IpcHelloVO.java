package org.lazy.oss.data.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** IPC hello：服务端身份与数据根；本服务不支持运行时切换数据根。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record IpcHelloVO(
        int protocolVersion,
        String service,
        String serviceVersion,
        String root,
        String pipe,
        long pid,
        boolean tokenRequired,
        List<String> publicOps,
        boolean rootSwitchingSupported,
        boolean switched) {
}
