package org.lazy.oss.data.vo;

/** 分享记录。 */
public record ShareVO(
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
