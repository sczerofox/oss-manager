package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/** data/oss.db 的 share_records 表：分享集合。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ShareIndex(int version, String lastId, List<ShareRecord> shares) {

    public static ShareIndex empty() {
        return new ShareIndex(1, "", List.of());
    }

    public ShareIndex normalized() {
        return new ShareIndex(1, lastId == null ? "" : lastId,
                shares == null ? List.of() : shares);
    }
}
