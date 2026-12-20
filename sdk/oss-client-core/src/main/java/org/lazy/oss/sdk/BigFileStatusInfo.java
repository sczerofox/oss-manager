package org.lazy.oss.sdk;

import java.util.List;

public record BigFileStatusInfo(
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
