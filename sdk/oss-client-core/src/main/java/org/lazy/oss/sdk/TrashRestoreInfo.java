package org.lazy.oss.sdk;

public record TrashRestoreInfo(
        String type,
        String name,
        String bucket,
        String project,
        String fileId,
        int files,
        long bytes,
        String message) {
}
