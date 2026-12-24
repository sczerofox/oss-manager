package org.lazy.oss.data.vo;

/** 口令确认后的链接前缀批量修正结果。 */
public record LinkConsistencyRepairVO(
        int updatedCount,
        String baseUrl,
        String message,
        LinkConsistencyReportVO report) {
}
