package org.lazy.oss.data.vo;

/** 创建分享的结果。 */
public record ShareCreateVO(
        String shareId,
        String token,
        String shareUrl,
        String fileId,
        String fileName,
        String expireTime,
        int maxDownloadCount,
        String message) {
}
