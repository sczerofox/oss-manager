package org.lazy.oss.data.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** 通用分页返回：records 为本页数据，total 是命中总数。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PageVO<T>(
        List<T> records,
        long total,
        int page,
        int size,
        int totalPages,
        String sort,
        String search) {

    public PageVO(List<T> records, long total, int page, int size, int totalPages) {
        this(records, total, page, size, totalPages, null, null);
    }
}
