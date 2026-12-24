package org.lazy.oss.data.vo;

import java.util.List;

/** 链接一致性检查报告：持久化链接前缀 vs 当前监听地址派生的访问前缀。 */
public record LinkConsistencyReportVO(
        String checkedAt,
        boolean consistent,
        String host,
        int port,
        String baseUrl,
        int totalLinks,
        int mismatchCount,
        List<LinkConsistencyItemVO> links) {
}
