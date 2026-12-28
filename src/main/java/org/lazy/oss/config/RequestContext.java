package org.lazy.oss.config;

/**
 * HTTP 请求级上下文覆盖（来自 {@code X-OSS-Bucket} / {@code X-OSS-Project} 请求头）。
 *
 * <p>没有设置上下文时，所有业务继续使用 data/oss.db 的全局当前桶/项目；
 * 管道（IPC）与 CLI 不设置该上下文，行为保持不变。</p>
 */
public final class RequestContext {

    public static final String HEADER_BUCKET = "X-OSS-Bucket";
    public static final String HEADER_PROJECT = "X-OSS-Project";

    private static final ThreadLocal<Values> CURRENT = new ThreadLocal<>();

    private RequestContext() {
    }

    /** 设置本次请求的客户端上下文；bucket 非空才视为启用覆盖。 */
    public static void set(String bucket, String project) {
        CURRENT.set(new Values(bucket, project));
    }

    public static void clear() {
        CURRENT.remove();
    }

    /** 请求是否携带了客户端上下文（即带了有效的 bucket 头）。 */
    public static boolean active() {
        Values values = CURRENT.get();
        return values != null && values.bucket() != null && !values.bucket().isBlank();
    }

    /** 客户端上下文的 bucket；未启用时返回 null。 */
    public static String bucket() {
        Values values = CURRENT.get();
        return values == null ? null : values.bucket();
    }

    /** 客户端上下文的 project；未提供时返回 null/空字符串。 */
    public static String project() {
        Values values = CURRENT.get();
        return values == null ? null : values.project();
    }

    private record Values(String bucket, String project) {
    }
}
