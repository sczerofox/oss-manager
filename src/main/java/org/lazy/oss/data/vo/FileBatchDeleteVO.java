package org.lazy.oss.data.vo;

import java.util.List;

/** 批量删除结果：逐项处理，失败项不影响其它项。 */
public record FileBatchDeleteVO(
        int total,
        int deletedCount,
        int failedCount,
        List<FileDeleteVO> deleted,
        List<Failure> failed) {

    /** 单个标识删除失败的原因。 */
    public record Failure(String identifier, String code, String message) {
    }
}
