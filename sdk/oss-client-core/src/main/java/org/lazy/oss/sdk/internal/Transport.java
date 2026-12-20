package org.lazy.oss.sdk.internal;

import org.lazy.oss.sdk.DownloadLocation;
import org.lazy.oss.sdk.OssResult;

import java.nio.file.Path;
import java.util.Map;

/** Internal transport abstraction shared by the HTTP and named-pipe implementations. */
public interface Transport extends AutoCloseable {
    String mode();

    OssResult<Object> execute(String op, Map<String, Object> args, String token);

    OssResult<Object> uploadNormal(Path path, byte[] bytes, String fileName, String name,
                                   String md5, String bucket, String project, String token);

    OssResult<Object> uploadBigDirect(Path path, String name, String md5, String token);

    OssResult<Object> uploadChunk(String uploadId, int index, byte[] data, String token);

    OssResult<byte[]> preview(String identifier, String token);

    OssResult<DownloadLocation> download(String identifier, Path target, String token);

    OssResult<DownloadLocation> shareDownload(String shareToken, Path target);

    @Override
    void close();
}
