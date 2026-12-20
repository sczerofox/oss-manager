package org.lazy.oss.sdk;

public record ProjectDeleteInfo(
        String bucket,
        String project,
        String trashId,
        String trashedName,
        int files,
        long bytes,
        String message) {
}
