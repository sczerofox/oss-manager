package org.lazy.oss.data.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 一条数据一致性异常。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ConsistencyIssueVO(
        String type,
        String category,
        String message,
        String fileId,
        String bucket,
        String project,
        String fileName,
        String shareId,
        String trashId,
        String path,
        Long expectedSize,
        Long actualSize,
        String expectedMd5,
        String actualMd5) {
}
