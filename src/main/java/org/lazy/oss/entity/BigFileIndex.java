package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** data/oss.db 的 big_files 表：已完成的大文件元数据集合 + 当天已分配的最大 big_file_id。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record BigFileIndex(int version, String lastId, List<FileRecord> files) {

    public static BigFileIndex empty() {
        return new BigFileIndex(1, "", List.of());
    }

    public BigFileIndex normalized() {
        return new BigFileIndex(1, lastId == null ? "" : lastId,
                files == null ? List.of() : files);
    }
}
