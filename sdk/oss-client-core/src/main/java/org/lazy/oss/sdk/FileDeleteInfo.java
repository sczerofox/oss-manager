package org.lazy.oss.sdk;

public record FileDeleteInfo(
        String fileId,
        String fileName,
        String bucket,
        String project,
        long size,
        String md5,
        String extension,
        String fileType,
        String trashId,
        String message) {
}
