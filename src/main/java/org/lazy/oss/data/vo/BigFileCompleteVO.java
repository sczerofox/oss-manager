package org.lazy.oss.data.vo;

/** 大文件合并完成后的结果。 */
public record BigFileCompleteVO(FileVO file, int chunks, long size, String message) {
}
