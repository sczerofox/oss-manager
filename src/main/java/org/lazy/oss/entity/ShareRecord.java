package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * 一条分享记录。
 *
 * <p>token 是公开链接里的随机标识；shareId 是内部管理标识。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ShareRecord(
        String shareId,
        String token,
        String fileId,
        String fileName,
        String bucket,
        String project,
        long size,
        String md5,
        String extension,
        String fileType,
        int maxDownloadCount,
        int downloadCount,
        String expireTime,
        boolean isValid,
        String createdAt,
        String lastDownloadAt) {
}
