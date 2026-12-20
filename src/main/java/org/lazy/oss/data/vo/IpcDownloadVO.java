package org.lazy.oss.data.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

/** IPC file.download 返回：本地路径与文件元数据，不经过 HTTP。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record IpcDownloadVO(
        String fileId,
        String fileName,
        String bucket,
        String project,
        long size,
        String md5,
        String mimeType,
        String path) {
}
