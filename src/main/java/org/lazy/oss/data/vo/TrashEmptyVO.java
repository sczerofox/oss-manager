package org.lazy.oss.data.vo;

/** 清空回收站的结果（dryRun 时是预检结果）。 */
public record TrashEmptyVO(int files, long bytes, String message) {
}
