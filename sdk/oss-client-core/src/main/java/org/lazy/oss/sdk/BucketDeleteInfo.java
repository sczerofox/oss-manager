package org.lazy.oss.sdk;

public record BucketDeleteInfo(
        String bucket,
        String trashId,
        String trashedName,
        int files,
        long bytes,
        String message) {
}
