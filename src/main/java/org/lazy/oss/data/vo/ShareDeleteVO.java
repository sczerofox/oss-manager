package org.lazy.oss.data.vo;

/** 删除（失效）分享的结果。 */
public record ShareDeleteVO(String shareId, String fileName, boolean isValid, String message) {
}
