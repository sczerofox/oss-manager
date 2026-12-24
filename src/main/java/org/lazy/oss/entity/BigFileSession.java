package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** data/oss.db 的 big_file_sessions 表 里的上传会话；分片在同目录的 chunks/。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BigFileSession(
        int version,
        String uploadId,
        String fileName,
        long size,
        long chunkSize,
        int totalChunks,
        String md5,
        String bucket,
        String project,
        String createdAt,
        String expiresAt) {
}
