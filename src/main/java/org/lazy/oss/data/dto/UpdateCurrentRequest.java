package org.lazy.oss.data.dto;

/** 切换当前上下文：bucket 为 null 表示不变，project 为空串表示清空。 */
public record UpdateCurrentRequest(String bucket, String project) {
}
