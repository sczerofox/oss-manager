package org.lazy.oss.sdk;

public record ShareCreateInfo(
        String shareId,
        String token,
        String shareUrl,
        String fileId,
        String fileName,
        String expireTime,
        int maxDownloadCount,
        String message) {
}
