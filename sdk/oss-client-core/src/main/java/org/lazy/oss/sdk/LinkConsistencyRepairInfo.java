package org.lazy.oss.sdk;

public record LinkConsistencyRepairInfo(
        int updatedCount,
        String baseUrl,
        String message,
        LinkConsistencyReportInfo report) {
}
