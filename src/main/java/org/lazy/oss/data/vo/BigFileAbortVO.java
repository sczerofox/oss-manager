package org.lazy.oss.data.vo;

/** 取消大文件上传的结果。 */
public record BigFileAbortVO(String uploadId, String message) {
}
