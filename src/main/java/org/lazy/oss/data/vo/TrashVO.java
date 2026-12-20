package org.lazy.oss.data.vo;

/** 回收站里的一条条目：桶级 / 项目级 / 文件级。 */
public record TrashVO(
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
