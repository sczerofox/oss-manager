package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** data/oss.db 的 trash_records 表：回收站索引（桶 / 项目 / 文件）。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TrashIndex(int version, String lastId, List<TrashRecord> trash) {

    public static TrashIndex empty() {
        return new TrashIndex(1, "", List.of());
    }

    public TrashIndex normalized() {
        return new TrashIndex(1, lastId == null ? "" : lastId,
                trash == null ? List.of() : trash);
    }
}
