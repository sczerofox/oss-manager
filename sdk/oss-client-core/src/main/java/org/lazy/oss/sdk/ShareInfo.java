package org.lazy.oss.sdk;

public record ShareInfo(
        String shareId,
        String token,
        String shareUrl,
        String fileId,
        String fileName,
        String bucket,
        String project,
        long size,
        String expireTime,
        int maxDownloadCount,
        int downloadCount,
        boolean isValid,
        String createdAt,
        String lastDownloadAt) {
}
