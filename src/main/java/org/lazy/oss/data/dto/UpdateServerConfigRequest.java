package org.lazy.oss.data.dto;

/** 修改 config/server.json 中监听与对外地址配置的请求；未传字段保持不变。 */
public record UpdateServerConfigRequest(Boolean enabled, String host, Integer port,
                                        String ipAddress, String baseUrl) {
}
