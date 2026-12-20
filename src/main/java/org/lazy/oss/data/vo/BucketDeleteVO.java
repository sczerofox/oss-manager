package org.lazy.oss.data.vo;

/** 删除 Bucket（移入回收站）的结果。 */
public record BucketDeleteVO(
        String bucket,
        String trashId,
        String trashedName,
        int files,
        long bytes,
        String message) {
}
