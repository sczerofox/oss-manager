package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * config/server.json：HTTP 入口开关、监听地址、对外展示 IP 与基地址。
 *
 * <p>ip_address 默认 0.0.0.0（通配，视为未指定）；对外链接优先用它拼接
 * http://ip_address:port，为空或通配时回退 base_url，再回退监听 host:port。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ServerEntity(int version, boolean enabled, String host, int port,
                           String ipAddress, String baseUrl) {

    @JsonCreator
    public static ServerEntity fromJson(
            @JsonProperty("version") Integer version,
            @JsonProperty("enabled") Boolean enabled,
            @JsonProperty("host") String host,
            @JsonProperty("port") Integer port,
            @JsonProperty("ip_address") String ipAddress,
            @JsonProperty("base_url") String baseUrl) {
        ServerEntity defaults = defaults();
        return new ServerEntity(
                version == null ? defaults.version : version,
                enabled == null ? defaults.enabled : enabled,
                host == null ? defaults.host : host,
                port == null ? defaults.port : port,
                ipAddress == null ? defaults.ipAddress : ipAddress,
                baseUrl == null ? defaults.baseUrl() : baseUrl);
    }

    public static ServerEntity defaults() {
        return new ServerEntity(1, true, "localhost", 4122, "0.0.0.0", "");
    }

    public ServerEntity normalized() {
        ServerEntity defaults = defaults();
        String normalizedHost = (host == null || host.isBlank()) ? defaults.host : host.trim();
        int normalizedPort = (port < 1 || port > 65535) ? defaults.port : port;
        String normalizedIpAddress = ipAddress == null ? defaults.ipAddress : ipAddress.trim();
        String normalizedBaseUrl = baseUrl == null ? "" : baseUrl.trim();
        return new ServerEntity(1, enabled, normalizedHost, normalizedPort,
                normalizedIpAddress, normalizedBaseUrl);
    }
}
