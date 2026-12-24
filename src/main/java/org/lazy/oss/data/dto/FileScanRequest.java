package org.lazy.oss.data.dto;

/** 扫描当前项目目录并导入文件的请求体；password 为当前账号口令，用于执行前确认。 */
public record FileScanRequest(String password) {
}
