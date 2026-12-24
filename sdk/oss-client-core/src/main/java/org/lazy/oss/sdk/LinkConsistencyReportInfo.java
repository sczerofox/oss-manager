package org.lazy.oss.sdk;

import java.util.List;

public record LinkConsistencyReportInfo(
        String checkedAt,
        boolean consistent,
        String host,
        int port,
        String baseUrl,
        int totalLinks,
        int mismatchCount,
        List<LinkConsistencyItemInfo> links) {
}
