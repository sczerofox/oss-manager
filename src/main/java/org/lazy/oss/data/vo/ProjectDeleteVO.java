package org.lazy.oss.data.vo;

/** 删除 Project（移入回收站）的结果。 */
public record ProjectDeleteVO(
        String bucket,
        String project,
        String trashId,
        String trashedName,
        int files,
        long bytes,
        String message) {
}
