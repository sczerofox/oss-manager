package org.lazy.oss.sdk;

/** 扫描导入时跳过的一个条目（文件名 + 原因）。 */
public record FileScanSkippedInfo(String fileName, String reason) {
}
