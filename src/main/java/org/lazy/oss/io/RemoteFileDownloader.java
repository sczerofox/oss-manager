package org.lazy.oss.io;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Optional;

/**
 * URL 上传的下载层：按 http/https 流式抓取远程内容到 temp/，边写边校验大小并计算 MD5。
 * 只负责网络读取与暂存，不判断文件重名或写入 file.json。
 */
@Component
public class RemoteFileDownloader {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(300);

    private final FileStorage storage;
    private final HttpClient client;

    public RemoteFileDownloader(FileStorage storage) {
        this.storage = storage;
        this.client = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    /**
     * 下载远程文件到隔离的临时文件。
     *
     * @param uri      已经过 UrlUtils 校验的 http/https 地址
     * @param maxBytes 上传大小上限，边读边判断
     */
    public FileStorage.StoredFile download(URI uri, long maxBytes) {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(REQUEST_TIMEOUT)
                .header("Accept-Encoding", "identity")
                .GET()
                .build();
        HttpResponse<InputStream> response;
        try {
            response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException e) {
            throw new BizException(ErrorCode.DOWNLOAD_TIMEOUT, "下载超时：" + uri);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(ErrorCode.DOWNLOAD_FAILED, "下载被中断：" + uri);
        } catch (IOException | IllegalArgumentException e) {
            throw new BizException(ErrorCode.DOWNLOAD_FAILED,
                    "下载失败：" + (e.getMessage() == null ? uri.toString() : e.getMessage()));
        }

        if (response.statusCode() != 200) {
            closeQuietly(response.body());
            throw new BizException(ErrorCode.DOWNLOAD_FAILED,
                    "下载失败：HTTP " + response.statusCode() + "，来源：" + uri);
        }

        String encoding = response.headers().firstValue("Content-Encoding").orElse("").trim();
        if (!encoding.isEmpty() && !encoding.equalsIgnoreCase("identity")) {
            closeQuietly(response.body());
            throw new BizException(ErrorCode.DOWNLOAD_FAILED,
                    "下载失败：服务器返回了 " + encoding + " 压缩内容，暂不支持");
        }

        long expectedSize = -1;
        Optional<String> lengthHeader = response.headers().firstValue("Content-Length");
        if (lengthHeader.isPresent()) {
            try {
                expectedSize = Long.parseLong(lengthHeader.get().trim());
            } catch (NumberFormatException e) {
                closeQuietly(response.body());
                throw new BizException(ErrorCode.DOWNLOAD_FAILED,
                        "下载失败：Content-Length 无效：" + lengthHeader.get());
            }
            if (expectedSize < 0) {
                closeQuietly(response.body());
                throw new BizException(ErrorCode.DOWNLOAD_FAILED,
                        "下载失败：Content-Length 无效：" + expectedSize);
            }
            if (expectedSize > maxBytes) {
                closeQuietly(response.body());
                throw new BizException(ErrorCode.SIZE_LIMIT_EXCEEDED,
                        "文件超过上传上限（" + expectedSize + " > " + maxBytes + " 字节）");
            }
        }

        FileStorage.StoredFile stored = null;
        try {
            try (InputStream input = response.body()) {
                try {
                    stored = storage.store(input, maxBytes);
                } catch (BizException e) {
                    if (e.code() == ErrorCode.IO_ERROR) {
                        throw new BizException(ErrorCode.DOWNLOAD_FAILED,
                                "下载失败：" + e.getMessage());
                    }
                    throw e;
                }
            }
        } catch (BizException e) {
            throw e;
        } catch (IOException e) {
            if (stored != null) {
                storage.deleteQuietly(stored.path());
            }
            throw new BizException(ErrorCode.DOWNLOAD_FAILED,
                    "下载失败：" + (e.getMessage() == null ? uri.toString() : e.getMessage()));
        }

        if (expectedSize >= 0 && stored.size() != expectedSize) {
            storage.deleteQuietly(stored.path());
            throw new BizException(ErrorCode.DOWNLOAD_FAILED,
                    "下载失败：Content-Length 不符（期望 " + expectedSize
                            + "，实际 " + stored.size() + " 字节）");
        }
        return stored;
    }

    private static void closeQuietly(InputStream input) {
        if (input != null) {
            try {
                input.close();
            } catch (IOException ignored) {
                // 响应体关闭失败不影响错误结果
            }
        }
    }
}
