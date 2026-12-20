package org.lazy.oss.data.vo;

/** 恢复桶 / 项目 / 文件的结果。 */
public record TrashRestoreVO(
        String type,
        String name,
        String bucket,
        String project,
        String fileId,
        int files,
        long bytes,
        String message) {
}
