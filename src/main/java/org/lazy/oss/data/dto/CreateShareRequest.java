package org.lazy.oss.data.dto;

/** 创建分享的请求体；fileId / fileName 二选一。 */
public record CreateShareRequest(
        String fileId,
        String fileName,
        Integer expireDays,
        Integer maxDownloads) {
}
