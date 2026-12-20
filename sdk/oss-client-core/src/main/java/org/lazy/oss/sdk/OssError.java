package org.lazy.oss.sdk;

/**
 * Error returned by oss-manager or produced by the SDK itself.
 */
public record OssError(String code, String message, int httpStatus) {
    public static OssError of(String code, String message, int httpStatus) {
        return new OssError(code == null ? "OSS-800" : code, message == null ? "" : message, httpStatus);
    }

    public static OssError local(String code, String message) {
        return of(code, message, 0);
    }

    public boolean isUnauthorized() {
        return "OSS-018".equals(code) || "OSS-019".equals(code);
    }

    public boolean isConfirmRequired() {
        return "OSS-016".equals(code);
    }
}
