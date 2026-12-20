package org.lazy.oss.sdk;

/**
 * Checked-lite exception style alternative to inspecting {@link OssResult}.
 */
public class OssException extends RuntimeException {
    private final OssError error;

    public OssException(OssError error) {
        super(error == null ? "oss-manager error" : "[" + error.code() + "] " + error.message());
        this.error = error == null ? OssError.local("OSS-800", "oss-manager error") : error;
    }

    public OssError error() {
        return error;
    }

    public String code() {
        return error.code();
    }

    public int httpStatus() {
        return error.httpStatus();
    }
}
