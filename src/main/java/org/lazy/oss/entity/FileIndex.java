package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** data/oss.db 的 files 表：文件元数据集合 + 当天已分配的最大 file_id。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record FileIndex(int version, String lastId, List<FileRecord> files) {

    public static FileIndex empty() {
        return new FileIndex(1, "", List.of());
    }

    public FileIndex normalized() {
        return new FileIndex(1, lastId == null ? "" : lastId,
                files == null ? List.of() : files);
    }
}
