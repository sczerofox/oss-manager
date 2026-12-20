package org.lazy.oss.data.vo;

/** 文件软删除的结果。 */
public record FileDeleteVO(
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
