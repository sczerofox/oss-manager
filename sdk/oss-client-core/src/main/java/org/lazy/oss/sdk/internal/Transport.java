package org.lazy.oss.sdk.internal;

import org.lazy.oss.sdk.DownloadLocation;
import org.lazy.oss.sdk.OssResult;

import java.nio.file.Path;
import java.util.Map;

/** Internal transport abstraction shared by the HTTP and named-pipe implementations. */
public interface Transport extends AutoCloseable {
    String mode();

    OssResult<Object> execute(String op, Map<String, Object> args, String token);

    /**
     * 携带单次调用 project 覆盖的 HTTP 上下文执行；管道模式忽略该覆盖（始终使用服务端全局当前上下文）。
     */
    default OssResult<Object> execute(String op, Map<String, Object> args, String token, String project) {
        return execute(op, args, token);
    }

    /**
     * 普通文件上传：桶固定使用服务端当前上下文（SDK 不传 bucket），
     * project 非空时指定目标 Project，空则用当前 Project。
     */
    OssResult<Object> uploadNormal(Path path, byte[] bytes, String fileName, String name,
                                   String md5, String project, String token);

    OssResult<Object> uploadBigDirect(Path path, String name, String md5, String token);

    OssResult<Object> uploadChunk(String uploadId, int index, byte[] data, String token);

    OssResult<byte[]> preview(String identifier, String token);

    default OssResult<byte[]> preview(String identifier, String token, String project) {
        return preview(identifier, token);
    }

    OssResult<DownloadLocation> download(String identifier, Path target, String token);

    default OssResult<DownloadLocation> download(String identifier, Path target, String token,
                                                 String project) {
        return download(identifier, target, token);
    }

    OssResult<DownloadLocation> shareDownload(String shareToken, Path target);

    @Override
    void close();
}
