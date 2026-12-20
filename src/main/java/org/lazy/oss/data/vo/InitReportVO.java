package org.lazy.oss.data.vo;

import java.util.List;

/** 数据根初始化的结果（新建了哪些目录 / 文件 / 桶 / 项目）。 */
public record InitReportVO(
        String root,
        boolean ready,
        List<String> createdDirectories,
        List<String> createdFiles,
        List<String> createdBuckets,
        List<String> createdProjects) {
}
