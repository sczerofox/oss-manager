package org.lazy.oss.sdk;

import java.util.List;
import java.util.Map;

public record ConsistencyReportInfo(
        String checkedAt,
        boolean consistent,
        int issueCount,
        Map<String, Integer> issueCounts,
        int checkedNormalFiles,
        int checkedBigFiles,
        int checkedRepositoryFiles,
        int checkedTrashEntries,
        int checkedShares,
        List<ConsistencyIssueInfo> issues) {
}
