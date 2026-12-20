package org.lazy.oss.sdk;

import java.time.Duration;

/**
 * Immutable client configuration. Environment fallbacks are applied by
 * {@link #builder()} so a JDBC-style plain Java setup needs no container:
 * OSS_BASE_URL, OSS_PIPE, OSS_TOKEN, OSS_USERNAME, OSS_PASSWORD, OSS_BUCKET,
 * OSS_PROJECT.
 */
public record OssClientConfig(
        TransportMode transport,
        String baseUrl,
        String pipeName,
        String token,
        String username,
        String password,
        String bucket,
        String project,
        Duration connectTimeout,
        Duration requestTimeout,
        Duration uploadTimeout,
        Duration downloadTimeout,
        boolean autoLogin,
        boolean autoContext) {

    public static final String DEFAULT_PIPE = "\\\\.\\pipe\\oss-manager.control";

    public enum TransportMode {
        HTTP, PIPE
    }

    public static Builder builder() {
        return new Builder();
    }

    public String resolvedPipeName() {
        String name = pipeName;
        if (name == null || name.isBlank()) {
            name = System.getenv("OSS_PIPE");
        }
        if (name == null || name.isBlank()) {
            name = DEFAULT_PIPE;
        }
        return name.startsWith("\\\\.\\pipe\\") ? name : "\\\\.\\pipe\\" + name;
    }

    public String resolvedBaseUrl() {
        String url = baseUrl == null || baseUrl.isBlank() ? "http://localhost:4122" : baseUrl.trim();
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return url;
    }

    public static final class Builder {
        private TransportMode transport = TransportMode.HTTP;
        private String baseUrl = env("OSS_BASE_URL");
        private String pipeName = env("OSS_PIPE");
        private String token = env("OSS_TOKEN");
        private String username = env("OSS_USERNAME");
        private String password = env("OSS_PASSWORD");
        private String bucket = env("OSS_BUCKET");
        private String project = env("OSS_PROJECT");
        private Duration connectTimeout = Duration.ofSeconds(10);
        private Duration requestTimeout = Duration.ofSeconds(30);
        private Duration uploadTimeout = Duration.ofMinutes(30);
        private Duration downloadTimeout = Duration.ofMinutes(30);
        private boolean autoLogin = true;
        private boolean autoContext = true;

        private static String env(String name) {
            String value = System.getenv(name);
            return value == null || value.isBlank() ? null : value;
        }

        public Builder transport(TransportMode transport) {
            this.transport = transport == null ? TransportMode.HTTP : transport;
            return this;
        }

        public Builder http() {
            return transport(TransportMode.HTTP);
        }

        public Builder pipe() {
            return transport(TransportMode.PIPE);
        }

        public Builder baseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
            return this;
        }

        public Builder pipeName(String pipeName) {
            this.pipeName = pipeName;
            return this;
        }

        public Builder token(String token) {
            this.token = token;
            return this;
        }

        public Builder credentials(String username, String password) {
            this.username = username;
            this.password = password;
            return this;
        }

        public Builder username(String username) {
            this.username = username;
            return this;
        }

        public Builder password(String password) {
            this.password = password;
            return this;
        }

        public Builder bucket(String bucket) {
            this.bucket = bucket;
            return this;
        }

        public Builder project(String project) {
            this.project = project;
            return this;
        }

        public Builder connectTimeout(Duration value) {
            this.connectTimeout = requirePositive(value, "connect timeout");
            return this;
        }

        public Builder requestTimeout(Duration value) {
            this.requestTimeout = requirePositive(value, "request timeout");
            return this;
        }

        public Builder uploadTimeout(Duration value) {
            this.uploadTimeout = requirePositive(value, "upload timeout");
            return this;
        }

        public Builder downloadTimeout(Duration value) {
            this.downloadTimeout = requirePositive(value, "download timeout");
            return this;
        }

        public Builder autoLogin(boolean autoLogin) {
            this.autoLogin = autoLogin;
            return this;
        }

        public Builder autoContext(boolean autoContext) {
            this.autoContext = autoContext;
            return this;
        }

        private static Duration requirePositive(Duration value, String name) {
            if (value == null || value.isNegative() || value.isZero()) {
                throw new IllegalArgumentException(name + " must be positive");
            }
            return value;
        }

        public OssClientConfig build() {
            return new OssClientConfig(transport, baseUrl, pipeName, token, username, password,
                    bucket, project, connectTimeout, requestTimeout, uploadTimeout, downloadTimeout,
                    autoLogin, autoContext);
        }
    }
}
