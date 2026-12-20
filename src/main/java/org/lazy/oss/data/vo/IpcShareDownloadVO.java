package org.lazy.oss.data.vo;

import com.fasterxml.jackson.annotation.JsonInclude;

/** IPC share.download 返回：公开分享目标文件的本地路径与元数据。 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record IpcShareDownloadVO(
        String fileName,
        String mimeType,
        long size,
        String path) {
}
