package org.lazy.oss.data.vo;

import java.util.List;
import java.util.Map;

/** 数据一致性检查报告。 */
public record ConsistencyReportVO(
        String checkedAt,
        boolean consistent,
        int issueCount,
        Map<String, Integer> issueCounts,
        int checkedNormalFiles,
        int checkedBigFiles,
        int checkedRepositoryFiles,
        int checkedTrashEntries,
        int checkedShares,
        List<ConsistencyIssueVO> issues) {
}
