package org.lazy.oss.data.vo;

/** 创建 Bucket 的结果：实际名称、是否被规范成小写、是否成为当前。 */
public record BucketCreateVO(String bucket, boolean renamed, String note, boolean current) {
}
