package org.lazy.oss.data.dto;

import java.util.List;

/** 批量删除文件的请求体；identifiers 同时接受 file_id 和文件名。 */
public record DeleteFilesRequest(List<String> identifiers) {
}
