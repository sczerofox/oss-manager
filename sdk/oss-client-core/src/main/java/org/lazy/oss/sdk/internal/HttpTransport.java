package org.lazy.oss.sdk.internal;

import org.lazy.oss.sdk.DownloadLocation;
import org.lazy.oss.sdk.OssClientConfig;
import org.lazy.oss.sdk.OssError;
import org.lazy.oss.sdk.OssResult;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** HTTP implementation of the oss-manager REST API. */
public final class HttpTransport implements Transport {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private final OssClientConfig config;
    private final HttpClient client;
    private final ThreadLocal<String> projectOverride = new ThreadLocal<>();

    public HttpTransport(OssClientConfig config) {
        this.config = config;
        this.client = HttpClient.newBuilder()
                .connectTimeout(config.connectTimeout())
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    @Override
    public String mode() {
        return "http";
    }

    @Override
    public OssResult<Object> execute(String op, Map<String, Object> args, String token) {
        return execute(op, args, token, null);
    }

    @Override
    public OssResult<Object> execute(String op, Map<String, Object> args, String token, String project) {
        return withProject(project, () -> executeRaw(op, args, token));
    }

    private OssResult<Object> executeRaw(String op, Map<String, Object> args, String token) {
        try {
            return switch (op) {
                case "system.ping" -> json("GET", "/api/system/ping", null, null, token, config.requestTimeout());
                case "system.status" -> json("GET", "/api/system/status", null, null, token, config.requestTimeout());
                case "system.consistency" -> json("GET", "/api/system/consistency", null, null, token, config.requestTimeout());
                case "system.link_consistency" -> json("GET", "/api/system/link-consistency", null, null, token, config.requestTimeout());
                case "system.link_consistency.repair" -> json("POST", "/api/system/link-consistency/repair", null,
                        body("password", args.get("password")), token, config.requestTimeout());
                case "user.login" -> json("POST", "/api/user/login", null,
                        body("username", args.get("username"), "password", args.get("password")),
                        token, config.requestTimeout());
                case "user.create" -> json("POST", "/api/user/create", null,
                        body("username", args.get("username"), "password", args.get("password")),
                        token, config.requestTimeout());
                case "user.profile" -> json("GET", "/api/user", null, null, token, config.requestTimeout());
                case "user.update", "user.password" -> json("POST", "/api/user/password", null,
                        body("username", args.get("username"),
                                "old_password", args.get("old_password"),
                                "new_password", args.get("new_password")),
                        token, config.requestTimeout());
                case "user.verify_password" -> json("POST", "/api/user/verify-password", null,
                        body("password", args.get("password")), token, config.requestTimeout());
                case "user.token.renew" -> json("POST", "/api/user/token/renew", null,
                        body("username", args.get("username"), "password", args.get("password")),
                        token, config.requestTimeout());
                case "user.check", "user.reset", "user.delete", "hello" -> unsupported(op);

                case "bucket.list" -> json("GET", "/api/bucket/list",
                        query("page", args.get("page"), "size", args.get("size")),
                        null, token, config.requestTimeout());
                case "bucket.create", "bucket.add" -> json("POST", "/api/bucket/add", null,
                        body("name", args.get("name")), token, config.requestTimeout());
                case "bucket.get", "bucket.info" -> json("GET",
                        "/api/bucket/info/" + segment(args.get("name")), null, null, token, config.requestTimeout());
                case "bucket.use" -> json("POST", "/api/bucket/use/" + segment(args.get("name")),
                        null, null, token, config.requestTimeout());
                case "bucket.delete" -> json("DELETE", "/api/bucket/delete/" + segment(args.get("name")),
                        query("force", args.getOrDefault("force", Boolean.FALSE), "time", time()),
                        null, token, config.requestTimeout());

                case "project.list" -> json("GET", "/api/project/list",
                        query("page", args.get("page"), "size", args.get("size")),
                        null, token, config.requestTimeout());
                case "project.create", "project.add" -> json("POST", "/api/project/add", null,
                        body("name", args.get("name")), token, config.requestTimeout());
                case "project.get", "project.info" -> json("GET",
                        "/api/project/info/" + segment(args.get("name")), null, null, token, config.requestTimeout());
                case "project.use" -> json("POST", "/api/project/use/" + segment(args.get("name")),
                        null, null, token, config.requestTimeout());
                case "project.delete" -> json("DELETE", "/api/project/delete/" + segment(args.get("name")),
                        query("force", args.getOrDefault("force", Boolean.FALSE), "time", time()),
                        null, token, config.requestTimeout());

                case "file.upload_url" -> json("POST", "/api/file/upload-url", null,
                        body("url", args.get("url"), "file_name", args.get("file_name")),
                        token, config.uploadTimeout());
                case "file.get" -> json("GET", "/api/file/info/" + segment(args.get("identifier")),
                        null, null, token, config.requestTimeout());
                case "file.list" -> json("GET", "/api/file/list",
                        query("page", args.get("page"), "size", args.get("size"),
                                "sort", args.get("sort"), "search", args.get("search")),
                        null, token, config.requestTimeout());
                case "file.list_big" -> json("GET", "/api/big-file/list",
                        query("page", args.get("page"), "size", args.get("size"),
                                "sort", args.get("sort"), "search", args.get("search")),
                        null, token, config.requestTimeout());
                case "file.delete" -> json("DELETE", "/api/file/delete/" + segment(args.get("identifier")),
                        null, null, token, config.requestTimeout());
                case "file.delete_batch" -> json("POST", "/api/file/delete-batch", null,
                        body("identifiers", args.get("identifiers")), token, config.requestTimeout());
                case "file.upload", "file.upload_big", "file.download", "file.preview" -> unsupported(op);

                case "trash.list" -> json("GET", "/api/trash/list",
                        query("page", args.get("page"), "size", args.get("size")),
                        null, token, config.requestTimeout());
                case "trash.get" -> json("GET", "/api/trash/info/" + segment(args.get("trash_id")),
                        null, null, token, config.requestTimeout());
                case "trash.restore" -> json("POST", "/api/trash/restore/" + segment(args.get("trash_id")),
                        query("force", args.getOrDefault("force", Boolean.FALSE)),
                        null, token, config.requestTimeout());
                case "trash.delete" -> json("DELETE", "/api/trash/delete/" + segment(args.get("trash_id")),
                        query("force", args.getOrDefault("force", Boolean.FALSE), "time", time()),
                        null, token, config.requestTimeout());
                case "trash.empty" -> json("DELETE", "/api/trash/empty",
                        query("force", args.getOrDefault("force", Boolean.FALSE), "time", time()),
                        null, token, config.requestTimeout());

                case "share.create", "share.add" -> json("POST", "/api/share/add", null,
                        body("file_id", args.get("file_id"), "file_name", args.get("file_name"),
                                "expire_days", args.get("expire_days"),
                                "max_downloads", args.get("max_downloads")),
                        token, config.requestTimeout());
                case "share.list" -> json("GET", "/api/share/list",
                        query("page", args.get("page"), "size", args.get("size")),
                        null, token, config.requestTimeout());
                case "share.get", "share.info" -> json("GET",
                        "/api/share/info/" + segment(args.get("share_id")),
                        null, null, token, config.requestTimeout());
                case "share.delete" -> json("DELETE", "/api/share/delete/" + segment(args.get("share_id")),
                        query("force", args.getOrDefault("force", Boolean.FALSE), "time", time()),
                        null, token, config.requestTimeout());
                case "share.download" -> unsupported(op);

                case "bigfile.init" -> json("POST", "/api/big-file/init", null,
                        body("file_name", args.get("file_name"), "size", args.get("size"),
                                "md5", args.get("md5"), "bucket", args.get("bucket"),
                                "project", args.get("project"), "chunk_size", args.get("chunk_size")),
                        token, config.requestTimeout());
                case "bigfile.status" -> json("GET", "/api/big-file/status/" + segment(args.get("upload_id")),
                        null, null, token, config.requestTimeout());
                case "bigfile.complete" -> json("POST", "/api/big-file/complete/" + segment(args.get("upload_id")),
                        null, null, token, config.requestTimeout());
                case "bigfile.abort" -> json("DELETE", "/api/big-file/abort/" + segment(args.get("upload_id")),
                        query("force", args.getOrDefault("force", Boolean.FALSE), "time", time()),
                        null, token, config.requestTimeout());
                case "bigfile.list" -> json("GET", "/api/big-file/list",
                        query("page", args.get("page"), "size", args.get("size"),
                                "sort", args.get("sort"), "search", args.get("search")),
                        null, token, config.requestTimeout());
                case "bigfile.sessions" -> json("GET", "/api/big-file/sessions",
                        query("page", args.get("page"), "size", args.get("size")),
                        null, token, config.requestTimeout());
                case "bigfile.upload_chunk" -> unsupported(op);

                case "config.get", "config.list" -> json("GET", "/api/config", null, null, token, config.requestTimeout());
                case "config.set_current" -> json("PUT", "/api/config/current", null,
                        body("bucket", args.get("bucket"), "project", args.get("project")),
                        token, config.requestTimeout());
                case "config.set_token_ttl" -> json("PUT", "/api/config/token-ttl", null,
                        body("token_ttl_seconds", args.get("token_ttl_seconds")),
                        token, config.requestTimeout());
                case "config.set_max_upload_size" -> json("PUT", "/api/config/max-upload-size", null,
                        body("max_upload_size", args.get("max_upload_size")), token, config.requestTimeout());
                case "config.server.get" -> json("GET", "/api/config/server", null, null, token, config.requestTimeout());
                case "config.server.set" -> json("PUT", "/api/config/server", null,
                        body("enabled", args.get("enabled"), "host", args.get("host"), "port", args.get("port")),
                        token, config.requestTimeout());
                default -> OssResult.fail(OssError.local("OSS-002", "未知操作：" + op));
            };
        } catch (IllegalArgumentException e) {
            return OssResult.fail(OssError.local("OSS-001", e.getMessage()));
        }
    }

    private static OssResult<Object> unsupported(String op) {
        return OssResult.fail(OssError.local("OSS-800",
                "HTTP 模式不支持该操作（" + op + "）；请使用命名管道模式"));
    }

    @Override
    public OssResult<Object> uploadNormal(Path path, byte[] bytes, String fileName, String name,
                                          String md5, String project, String token) {
        try {
            byte[] content = bytes != null ? bytes : Files.readAllBytes(path);
            String effectiveName = name == null || name.isBlank() ? fileName : name;
            Map<String, Object> query = new LinkedHashMap<>();
            // 桶固定使用服务端当前上下文，不发送 bucket；project 非空时指定目标 Project
            if (project != null && !project.isBlank()) {
                query.put("project", project);
            }
            if (effectiveName != null && !effectiveName.isBlank()) {
                query.put("name", effectiveName);
            }
            Multipart multipart = multipart("file", content, "upload.bin", "application/octet-stream");
            HttpRequest.Builder builder = applyContextHeaders(
                    base("/api/file/upload" + queryString(query)), project)
                    .timeout(config.uploadTimeout())
                    .header("Content-Type", "multipart/form-data; boundary=" + multipart.boundary())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(multipart.body()));
            if (token != null && !token.isBlank()) {
                builder.header("X-OSS-Token", token);
            }
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return envelope(response.body(), response.statusCode());
        } catch (IOException e) {
            return transportError("上传失败", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return transportError("上传被中断", e);
        } catch (IllegalArgumentException e) {
            return OssResult.fail(OssError.local("OSS-001", e.getMessage()));
        }
    }

    @Override
    public OssResult<Object> uploadBigDirect(Path path, String name, String md5, String token) {
        return OssResult.fail(OssError.local("OSS-800", "HTTP 模式不提供直接导入大文件接口，请使用 uploadBig 分片上传"));
    }

    @Override
    public OssResult<Object> uploadChunk(String uploadId, int index, byte[] data, String token) {
        try {
            Multipart multipart = multipart("file", data, "chunk.bin", "application/octet-stream");
            HttpRequest.Builder builder = applyContextHeaders(
                    base("/api/big-file/chunk/" + segment(uploadId) + "/" + index), null)
                    .timeout(config.uploadTimeout())
                    .header("Content-Type", "multipart/form-data; boundary=" + multipart.boundary())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(multipart.body()));
            if (token != null && !token.isBlank()) {
                builder.header("X-OSS-Token", token);
            }
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return envelope(response.body(), response.statusCode());
        } catch (IOException e) {
            return transportError("上传分片失败", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return transportError("上传分片被中断", e);
        } catch (IllegalArgumentException e) {
            return OssResult.fail(OssError.local("OSS-001", e.getMessage()));
        }
    }

    @Override
    public OssResult<byte[]> preview(String identifier, String token) {
        return preview(identifier, token, null);
    }

    @Override
    public OssResult<byte[]> preview(String identifier, String token, String project) {
        return withProject(project, () -> previewRaw(identifier, token));
    }

    private OssResult<byte[]> previewRaw(String identifier, String token) {
        try {
            HttpRequest.Builder builder = applyContextHeaders(
                    base("/api/file/preview/" + segment(identifier)), null)
                    .timeout(config.downloadTimeout()).GET();
            if (token != null && !token.isBlank()) {
                builder.header("X-OSS-Token", token);
            }
            HttpResponse<byte[]> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                return OssResult.ok(response.body());
            }
            return OssResult.fail(errorFromBody(new String(response.body(), StandardCharsets.UTF_8),
                    response.statusCode()));
        } catch (IOException e) {
            return transportError("预览失败", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return transportError("预览被中断", e);
        }
    }

    @Override
    public OssResult<DownloadLocation> download(String identifier, Path target, String token) {
        return download(identifier, target, token, null);
    }

    @Override
    public OssResult<DownloadLocation> download(String identifier, Path target, String token, String project) {
        return withProject(project, () -> downloadRaw(identifier, target, token));
    }

    private OssResult<DownloadLocation> downloadRaw(String identifier, Path target, String token) {
        if (target == null) {
            return OssResult.fail(OssError.local("OSS-001", "下载目标路径不能为空"));
        }
        OssResult<Object> info = execute("file.get", Map.of("identifier", identifier), token);
        if (info.isFailure()) {
            return OssResult.fail(info.error());
        }
        Map<String, Object> file = Json.map(info.data());
        try {
            HttpRequest.Builder builder = applyContextHeaders(
                    base("/api/file/download/" + segment(identifier)), null)
                    .timeout(config.downloadTimeout()).GET();
            if (token != null && !token.isBlank()) {
                builder.header("X-OSS-Token", token);
            }
            HttpResponse<InputStream> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream input = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    return OssResult.fail(errorFromBody(new String(input.readAllBytes(), StandardCharsets.UTF_8),
                            response.statusCode()));
                }
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
            }
            return OssResult.ok(new DownloadLocation(
                    text(file.get("file_id")), text(file.get("file_name")),
                    text(file.get("bucket")), text(file.get("project")),
                    number(file.get("size")), text(file.get("md5")), null, target.toString()));
        } catch (IOException e) {
            return transportError("下载失败", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return transportError("下载被中断", e);
        }
    }

    @Override
    public OssResult<DownloadLocation> shareDownload(String shareToken, Path target) {
        if (target == null) {
            return OssResult.fail(OssError.local("OSS-001", "下载目标路径不能为空"));
        }
        try {
            HttpRequest request = base("/api/share/s/" + segment(shareToken))
                    .timeout(config.downloadTimeout()).GET().build();
            HttpResponse<InputStream> response = client.send(request,
                    HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream input = response.body()) {
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    return OssResult.fail(errorFromBody(new String(input.readAllBytes(), StandardCharsets.UTF_8),
                            response.statusCode()));
                }
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }
                Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
            }
            long size = Files.size(target);
            return OssResult.ok(new DownloadLocation(null, target.getFileName().toString(),
                    null, null, size, null, null, target.toString()));
        } catch (IOException e) {
            return transportError("分享下载失败", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return transportError("分享下载被中断", e);
        }
    }

    private OssResult<Object> json(String method, String path, Map<String, Object> query,
                                   Object body, String token, java.time.Duration timeout) {
        try {
            HttpRequest.Builder builder = applyContextHeaders(
                    base(path + queryString(query)), null).timeout(timeout);
            if (token != null && !token.isBlank()) {
                builder.header("X-OSS-Token", token);
            }
            builder.header("Accept", "application/json");
            if (body != null) {
                builder.header("Content-Type", "application/json; charset=UTF-8");
                builder.method(method, HttpRequest.BodyPublishers.ofString(Json.stringify(body), StandardCharsets.UTF_8));
            } else {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return envelope(response.body(), response.statusCode());
        } catch (IOException e) {
            return transportError("请求失败", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return transportError("请求被中断", e);
        } catch (IllegalArgumentException e) {
            return OssResult.fail(OssError.local("OSS-001", e.getMessage()));
        }
    }

    private HttpRequest.Builder base(String path) {
        return HttpRequest.newBuilder(URI.create(config.resolvedBaseUrl() + path));
    }

    private HttpRequest.Builder applyContextHeaders(HttpRequest.Builder builder, String explicitProject) {
        String bucket = trimToNull(config.bucket());
        if (bucket == null) {
            return builder;
        }
        builder.header("X-OSS-Bucket", encode(bucket));
        String project = trimToNull(explicitProject);
        if (project == null) {
            project = trimToNull(projectOverride.get());
        }
        if (project == null) {
            project = trimToNull(config.project());
        }
        if (project != null) {
            builder.header("X-OSS-Project", encode(project));
        }
        return builder;
    }

    private <T> OssResult<T> withProject(String project, java.util.function.Supplier<OssResult<T>> action) {
        if (project == null || project.isBlank()) {
            return action.get();
        }
        String previous = projectOverride.get();
        projectOverride.set(project.trim());
        try {
            return action.get();
        } finally {
            if (previous == null) {
                projectOverride.remove();
            } else {
                projectOverride.set(previous);
            }
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String segment(Object value) {
        return encode(value == null ? "" : String.valueOf(value));
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    @SafeVarargs
    private static Map<String, Object> query(Object... pairs) {
        return body(pairs);
    }

    private static Map<String, Object> body(Object... pairs) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            Object value = pairs[i + 1];
            if (value != null) {
                result.put(String.valueOf(pairs[i]), value);
            }
        }
        return result;
    }

    private static String queryString(Map<String, Object> query) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Object> entry : query.entrySet()) {
            if (entry.getValue() != null) {
                parts.add(encode(entry.getKey()) + "=" + encode(String.valueOf(entry.getValue())));
            }
        }
        return parts.isEmpty() ? "" : "?" + String.join("&", parts);
    }

    private static String time() {
        return TIME.format(LocalDateTime.now());
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private record Multipart(byte[] body, String boundary) {
    }

    private static Multipart multipart(String field, byte[] content, String filename, String contentType)
            throws IOException {
        String boundary = "----OssSdk" + UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"" + field + "\"; filename=\"" + filename + "\"\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(content);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return new Multipart(out.toByteArray(), boundary);
    }

    private static <T> OssResult<T> transportError(String action, Exception e) {
        return OssResult.fail(OssError.local("OSS-800", action + "：" + e.getMessage()));
    }

    private static OssResult<Object> envelope(String body, int status) {
        if (body != null && !body.isBlank()) {
            try {
                Object parsed = Json.parse(body);
                Map<String, Object> envelope = Json.map(parsed);
                Object ok = envelope.get("ok");
                if (ok instanceof Boolean flag) {
                    if (flag) {
                        return OssResult.ok(envelope.get("data"));
                    }
                    Map<String, Object> error = Json.map(envelope.get("error"));
                    return OssResult.fail(OssError.of(text(error.get("code")),
                            text(error.get("message")), status));
                }
            } catch (RuntimeException ignored) {
                // fall through to an HTTP/protocol error
            }
        }
        if (status >= 200 && status < 300) {
            return OssResult.ok(null);
        }
        return OssResult.fail(OssError.of("OSS-800",
                "HTTP " + status + (body == null || body.isBlank() ? "" : ": " + body), status));
    }

    private static OssError errorFromBody(String body, int status) {
        OssResult<Object> result = envelope(body, status);
        if (result.isFailure()) {
            return result.error();
        }
        return OssError.of("OSS-800", "HTTP " + status, status);
    }

    @Override
    public void close() {
        // java.net.http.HttpClient has no close on Java 17; nothing to release.
    }
}
