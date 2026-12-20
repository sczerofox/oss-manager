package org.lazy.oss.sdk;

/** A server-side file path returned by (or downloaded from) oss-manager. */
public record DownloadLocation(
        String fileId,
        String fileName,
        String bucket,
        String project,
        long size,
        String md5,
        String mimeType,
        String path) {
}
