package org.lazy.oss.data.vo;

/** 文件列表 / 详情返回。 */
public record FileVO(
        String fileId,
        String fileName,
        String bucket,
        String project,
        long size,
        String md5,
        String extension,
        String fileType,
        String previewUrl,
        String downloadUrl) {
}
