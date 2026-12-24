package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * data/oss.db 的 trash_records 表 里的一条回收站记录（桶 / 项目 / 文件共用）。
 *
 * <p>file 条目用 fileId + bucket + project + name 定位文件；
 * bucket / project 条目用 trashedName 定位 trash/ 下的目录。</p>
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TrashRecord(
        String trashId,
        String type,
        String fileId,
        String name,
        String bucket,
        String project,
        String trashedName,
        long size,
        int files,
        String md5,
        String extension,
        String fileType,
        String trashReason,
        String deletedAt,
        boolean isDelete) {
}
