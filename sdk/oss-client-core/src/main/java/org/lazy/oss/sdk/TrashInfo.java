package org.lazy.oss.sdk;

public record TrashInfo(
        String trashId,
        String type,
        String fileId,
        String name,
        String bucket,
        String project,
        long size,
        int files,
        String md5,
        String extension,
        String fileType,
        String trashReason,
        String deletedAt,
        boolean isDelete,
        boolean present) {
}
