package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;

/** data/oss.db 的 server_config 表：HTTP 入口开关与地址。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ServerEntity(int version, boolean enabled, String host, int port) {

    @JsonCreator
    public static ServerEntity fromJson(
            @JsonProperty("version") Integer version,
            @JsonProperty("enabled") Boolean enabled,
            @JsonProperty("host") String host,
            @JsonProperty("port") Integer port) {
        ServerEntity defaults = defaults();
        return new ServerEntity(
                version == null ? defaults.version : version,
                enabled == null ? defaults.enabled : enabled,
                host == null ? defaults.host : host,
                port == null ? defaults.port : port);
    }

    public static ServerEntity defaults() {
        return new ServerEntity(1, true, "localhost", 4122);
    }

    public ServerEntity normalized() {
        ServerEntity defaults = defaults();
        String normalizedHost = (host == null || host.isBlank()) ? defaults.host : host.trim();
        int normalizedPort = (port < 1 || port > 65535) ? defaults.port : port;
        return new ServerEntity(1, enabled, normalizedHost, normalizedPort);
    }
}
