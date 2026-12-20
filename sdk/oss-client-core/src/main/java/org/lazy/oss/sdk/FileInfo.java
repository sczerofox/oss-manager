package org.lazy.oss.sdk;

/** Normal or large-file metadata. */
public record FileInfo(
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
