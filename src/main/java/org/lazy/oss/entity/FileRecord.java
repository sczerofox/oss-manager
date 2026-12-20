package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** file.json 里的一条记录（字段见 FMT 开发文档第 14 节）。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FileRecord(
        String fileId,
        String user,
        String bucket,
        String project,
        String fileName,
        String extension,
        String fileType,
        long size,
        String md5,
        boolean isTrash,
        String trashReason,
        String deletedAt) {
}
