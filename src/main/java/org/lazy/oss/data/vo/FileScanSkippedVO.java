package org.lazy.oss.data.vo;

/** 扫描导入时跳过的一个条目（文件名 + 跳过原因）。 */
public record FileScanSkippedVO(String fileName, String reason) {
}
