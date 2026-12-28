package org.lazy.oss.spring;

import org.lazy.oss.sdk.OssClientConfig;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** Spring Boot configuration properties for the oss-manager SDK. */
@ConfigurationProperties(prefix = "oss")
public class OssProperties {
    /** Enable the SDK auto-configuration. */
    private boolean enabled = true;
    /** Transport mode: http or pipe. */
    private String transport = "http";
    /** HTTP base URL, e.g. http://localhost:4122. */
    private String baseUrl;
    /** HTTP host/IP; when set together with port, equivalent to baseUrl=http://host:port. */
    private String host;
    /** HTTP port, range 1~65535; default 4122 when host is used. */
    private Integer port;
    /** Named pipe name; a short name is expanded to \\.\pipe\<name>. */
    private String pipeName;
    /** Access token; if absent, username/password are used for lazy login. */
    private String token;
    private String username;
    private String password;
    private String bucket;
    private String project;
    private Duration connectTimeout = Duration.ofSeconds(10);
    private Duration requestTimeout = Duration.ofSeconds(30);
    private Duration uploadTimeout = Duration.ofMinutes(30);
    private Duration downloadTimeout = Duration.ofMinutes(30);
    private boolean autoLogin = true;
    private boolean autoContext = true;
    /** Register a @RestControllerAdvice for OssException when Spring MVC is present. */
    private boolean exceptionAdvice = true;
    /** Register an actuator HealthIndicator when Spring Boot Actuator is present. */
    private boolean healthIndicator = true;

    public OssClientConfig toClientConfig() {
        OssClientConfig.Builder builder = OssClientConfig.builder();
        if (hasText(transport)) {
            String value = transport.trim().toLowerCase();
            if ("pipe".equals(value) || "named-pipe".equals(value) || "namedpipe".equals(value)) {
                builder.pipe();
            } else if ("http".equals(value) || "network".equals(value)) {
                builder.http();
            } else {
                throw new IllegalArgumentException("oss.transport must be http or pipe: " + transport);
            }
        }
        if (hasText(baseUrl)) {
            builder.baseUrl(baseUrl);
        }
        if (hasText(host)) {
            builder.host(host);
        }
        if (port != null) {
            builder.port(port);
        }
        if (hasText(pipeName)) {
            builder.pipeName(pipeName);
        }
        if (hasText(token)) {
            builder.token(token);
        }
        if (hasText(username)) {
            builder.username(username);
        }
        if (hasText(password)) {
            builder.password(password);
        }
        if (hasText(bucket)) {
            builder.bucket(bucket);
        }
        if (hasText(project)) {
            builder.project(project);
        }
        builder.connectTimeout(connectTimeout)
                .requestTimeout(requestTimeout)
                .uploadTimeout(uploadTimeout)
                .downloadTimeout(downloadTimeout)
                .autoLogin(autoLogin)
                .autoContext(autoContext);
        return builder.build();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getTransport() {
        return transport;
    }

    public void setTransport(String transport) {
        this.transport = transport;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getHost() {
        return host;
    }

    public void setHost(String host) {
        this.host = host;
    }

    public Integer getPort() {
        return port;
    }

    public void setPort(Integer port) {
        this.port = port;
    }

    public String getPipeName() {
        return pipeName;
    }

    public void setPipeName(String pipeName) {
        this.pipeName = pipeName;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public String getBucket() {
        return bucket;
    }

    public void setBucket(String bucket) {
        this.bucket = bucket;
    }

    public String getProject() {
        return project;
    }

    public void setProject(String project) {
        this.project = project;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getRequestTimeout() {
        return requestTimeout;
    }

    public void setRequestTimeout(Duration requestTimeout) {
        this.requestTimeout = requestTimeout;
    }

    public Duration getUploadTimeout() {
        return uploadTimeout;
    }

    public void setUploadTimeout(Duration uploadTimeout) {
        this.uploadTimeout = uploadTimeout;
    }

    public Duration getDownloadTimeout() {
        return downloadTimeout;
    }

    public void setDownloadTimeout(Duration downloadTimeout) {
        this.downloadTimeout = downloadTimeout;
    }

    public boolean isAutoLogin() {
        return autoLogin;
    }

    public void setAutoLogin(boolean autoLogin) {
        this.autoLogin = autoLogin;
    }

    public boolean isAutoContext() {
        return autoContext;
    }

    public void setAutoContext(boolean autoContext) {
        this.autoContext = autoContext;
    }

    public boolean isExceptionAdvice() {
        return exceptionAdvice;
    }

    public void setExceptionAdvice(boolean exceptionAdvice) {
        this.exceptionAdvice = exceptionAdvice;
    }

    public boolean isHealthIndicator() {
        return healthIndicator;
    }

    public void setHealthIndicator(boolean healthIndicator) {
        this.healthIndicator = healthIndicator;
    }
}
