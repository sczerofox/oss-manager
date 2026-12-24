package org.lazy.oss.data.dto;

/** 修改 data/oss.db 的 server_config 表 中监听配置的请求；未传字段保持不变。 */
public record UpdateServerConfigRequest(Boolean enabled, String host, Integer port) {
}
