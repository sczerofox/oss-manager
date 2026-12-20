package org.lazy.oss.data.dto;

/** 初始化大文件上传。 */
public record BigFileInitRequest(
        String fileName,
        long size,
        String md5,
        String bucket,
        String project,
        Long chunkSize) {
}
