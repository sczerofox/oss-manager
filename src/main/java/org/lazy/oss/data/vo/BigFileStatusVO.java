package org.lazy.oss.data.vo;

import java.util.List;

/** 大文件上传会话状态。 */
public record BigFileStatusVO(
        String uploadId,
        String fileName,
        long size,
        long chunkSize,
        int totalChunks,
        String md5,
        String bucket,
        String project,
        List<Integer> uploaded,
        List<Integer> missing,
        int receivedChunks,
        long receivedBytes,
        String createdAt,
        String expireTime) {
}
