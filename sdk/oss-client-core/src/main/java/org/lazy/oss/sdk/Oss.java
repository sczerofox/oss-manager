package org.lazy.oss.sdk;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Static facade for JDBC-style, quick setup. For applications that need
 * multiple independent connections create {@link OssClient} instances directly
 * and manage their lifecycle with try-with-resources.
 */
public final class Oss {
    private static final AtomicReference<OssClient> DEFAULT = new AtomicReference<>();

    private Oss() {
    }

    /** Connect to an HTTP service using a base URL and an optional token. */
    public static OssClient http(String baseUrl, String token) {
        return new OssClient(OssClientConfig.builder().http().baseUrl(baseUrl).token(token).build());
    }

    public static OssClient http(String baseUrl) {
        return http(baseUrl, null);
    }

    /** Connect to a named pipe. {@code pipeName} may be a short name or a full pipe path. */
    public static OssClient pipe(String pipeName) {
        return new OssClient(OssClientConfig.builder().pipe().pipeName(pipeName).build());
    }

    public static OssClient pipe() {
        return pipe(null);
    }

    public static OssClient connect(OssClientConfig config) {
        return new OssClient(Objects.requireNonNull(config, "config"));
    }

    /** Create a client from OSS_* environment variables (HTTP by default). */
    public static OssClient fromEnvironment() {
        return connect(OssClientConfig.builder().build());
    }

    /**
     * Convenience login: builds an HTTP client with credentials and performs
     * login immediately. Use {@link #http} for full control over retries.
     */
    public static OssClient login(String baseUrl, String username, String password) {
        return login(baseUrl, username, password, null, null);
    }

    public static OssClient login(String baseUrl, String username, String password,
                                  String bucket, String project) {
        OssClient client = new OssClient(OssClientConfig.builder()
                .http().baseUrl(baseUrl).username(username).password(password)
                .bucket(bucket).project(project).build());
        client.login().orThrow();
        return client;
    }

    /** Install the process-wide default client (closing the previous one). */
    public static void configure(OssClientConfig config) {
        OssClient replacement = connect(config);
        OssClient previous = DEFAULT.getAndSet(replacement);
        if (previous != null) {
            previous.close();
        }
    }

    /** Lazily create the process-wide default client from OSS_* environment variables. */
    public static OssClient get() {
        OssClient client = DEFAULT.get();
        if (client != null) {
            return client;
        }
        OssClient created = fromEnvironment();
        if (DEFAULT.compareAndSet(null, created)) {
            return created;
        }
        created.close();
        return DEFAULT.get();
    }

    /** Close and clear the process-wide default client. */
    public static void shutdown() {
        OssClient previous = DEFAULT.getAndSet(null);
        if (previous != null) {
            previous.close();
        }
    }
}
