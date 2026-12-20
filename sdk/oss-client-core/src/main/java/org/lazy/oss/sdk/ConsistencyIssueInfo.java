package org.lazy.oss.sdk;

public record ConsistencyIssueInfo(
        String type,
        String category,
        String message,
        String fileId,
        String bucket,
        String project,
        String fileName,
        String shareId,
        String trashId,
        String path,
        Long expectedSize,
        Long actualSize,
        String expectedMd5,
        String actualMd5) {
}
