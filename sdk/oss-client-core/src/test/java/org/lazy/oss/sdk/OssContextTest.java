package org.lazy.oss.sdk;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SDK HTTP 请求级上下文：按客户端配置发送 X-OSS-Bucket / X-OSS-Project，不调用 global set_current。 */
class OssContextTest {

    @TempDir
    Path tempDir;

    private HttpServer server;
    private final List<Request> requests = new ArrayList<>();
    private OssClient client;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (client != null) {
            client.close();
            client = null;
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void sendsConfiguredBucketAndProjectHeadersWithoutSetCurrent() {
        client = new OssClient(OssClientConfig.builder()
                .http()
                .host("127.0.0.1")
                .port(server.getAddress().getPort())
                .token("test-token")
                .bucket("pet")
                .project("images")
                .autoLogin(false)
                .build());

        assertEquals("http://127.0.0.1:" + server.getAddress().getPort(),
                client.config().resolvedBaseUrl());

        // autoContext 默认 true，但配置了 bucket 时只发请求头，绝不调用 config.set_current
        client.listFiles().orThrow();
        Request list = last();
        assertEquals("/api/file/list", list.path());
        assertEquals("pet", list.bucket());
        assertEquals("images", list.project());
        assertFalse(requests.stream().anyMatch(r -> r.path().equals("/api/config/current")),
                "不应调用全局 config.set_current");

        // 函数级 project 覆盖只影响本次请求
        client.listFiles(1, 20, "name", null, "audio").orThrow();
        Request overridden = last();
        assertEquals("pet", overridden.bucket());
        assertEquals("audio", overridden.project());
        assertEquals("images", client.config().project());
        client.listFiles().orThrow();
        assertEquals("images", last().project(), "单次覆盖不应改变默认 project");

        // getFile 的 project 参数
        client.getFile("x", "other").orThrow();
        assertEquals("other", last().project());

        // preview 的 project 参数
        byte[] preview = client.preview("x", "banner").orThrow();
        assertEquals("hello", new String(preview, StandardCharsets.UTF_8));
        assertEquals("banner", last().project());

        // upload 携带桶头 + project 参数
        try {
            Path file = tempDir.resolve("a.txt");
            Files.writeString(file, "content", StandardCharsets.UTF_8);
            client.upload(file, "a.txt", "archive").orThrow();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        Request upload = last();
        assertTrue(upload.path().startsWith("/api/file/upload"), upload.path());
        assertTrue(upload.query().contains("project=archive"), upload.query());
        assertEquals("pet", upload.bucket());
        assertEquals("archive", upload.project());

        // 配置了自有上下文的客户端禁止切换全局上下文
        int before = requests.size();
        assertTrue(client.useBucket("other").isFailure());
        assertTrue(client.useProject("other").isFailure());
        assertTrue(client.setCurrent("pet", "other").isFailure());
        assertEquals(before, requests.size(), "被拒绝的全局切换不应发出请求");
    }

    @Test
    void bucketOnlySendsNoProjectHeaderAndLegacyClientSendsNoContextHeaders() {
        client = new OssClient(OssClientConfig.builder()
                .http()
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                .token("test-token")
                .bucket("pet")
                .autoLogin(false)
                .build());
        client.listFiles(1, 10, null, null, "images").orThrow();
        Request bucketOnly = last();
        assertEquals("pet", bucketOnly.bucket());
        assertEquals("images", bucketOnly.project());

        // 不带 project 重载时只发送 bucket 头，不发送 project 头
        try {
            // 需要一个不要求 project 的调用；project.list 使用配置桶上下文
            client.listProjects().orThrow();
        } catch (RuntimeException ignored) {
            // 响应解析失败不影响请求头断言
        }
        Request projects = last();
        assertEquals("pet", projects.bucket());
        assertNull(projects.project(), "客户端未配置 project 时不应发送 X-OSS-Project");

        OssClient legacy = new OssClient(OssClientConfig.builder()
                .http()
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                .token("test-token")
                .autoLogin(false)
                .build());
        try {
            legacy.listFiles().orThrow();
        } finally {
            legacy.close();
        }
        Request legacyRequest = last();
        assertNull(legacyRequest.bucket());
        assertNull(legacyRequest.project());
        // 无 bucket 配置的客户端仍可调用全局切换
        // （这里只验证没有本地拦截；请求到达 mock 服务端）
        legacy = new OssClient(OssClientConfig.builder()
                .http()
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                .token("test-token")
                .autoLogin(false)
                .build());
        try {
            int before = requests.size();
            try {
                legacy.useProject("images");
            } catch (RuntimeException ignored) {
                // 响应结构可能解析失败，但应已发出请求
            }
            assertEquals(before + 1, requests.size());
        } finally {
            legacy.close();
        }
    }

    @Test
    void pipeModeRejectsClientBucketOrProject() {
        assertThrows(IllegalArgumentException.class, () -> new OssClient(OssClientConfig.builder()
                .pipe()
                .bucket("pet")
                .build()));
        assertThrows(IllegalArgumentException.class, () -> new OssClient(OssClientConfig.builder()
                .pipe()
                .project("images")
                .build()));
    }

    private Request last() {
        assertFalse(requests.isEmpty(), "应有请求");
        return requests.get(requests.size() - 1);
    }

    private void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        String query = exchange.getRequestURI().getRawQuery() == null
                ? "" : exchange.getRequestURI().getRawQuery();
        Headers headers = exchange.getRequestHeaders();
        requests.add(new Request(path, query, headers.getFirst("X-OSS-Bucket"),
                headers.getFirst("X-OSS-Project")));
        exchange.getRequestBody().readAllBytes();
        byte[] bytes;
        if (path.startsWith("/api/file/preview/")) {
            bytes = "hello".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, bytes.length);
        } else if (path.equals("/api/file/upload")) {
            bytes = ("{\"ok\":true,\"data\":{\"file_id\":\"oss-file-20261228-1\","
                    + "\"file_name\":\"a.txt\",\"bucket\":\"pet\",\"project\":\"archive\","
                    + "\"size\":7,\"md5\":\"0123456789abcdef0123456789abcdef\","
                    + "\"extension\":\".txt\",\"file_type\":\"text\","
                    + "\"preview_url\":\"http://localhost:4122/api/file/preview/a.txt\","
                    + "\"download_url\":\"http://localhost:4122/api/file/download/a.txt\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
        } else if (path.equals("/api/file/list")) {
            bytes = ("{\"ok\":true,\"data\":{\"records\":[],\"total\":0,\"page\":1,\"size\":10,"
                    + "\"total_pages\":0}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
        } else if (path.equals("/api/file/info/x")) {
            bytes = ("{\"ok\":true,\"data\":{\"file_id\":\"x\",\"file_name\":\"x.txt\","
                    + "\"bucket\":\"pet\",\"project\":\"other\",\"size\":1,"
                    + "\"md5\":\"0123456789abcdef0123456789abcdef\",\"extension\":\".txt\","
                    + "\"file_type\":\"text\",\"preview_url\":\"\",\"download_url\":\"\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
        } else {
            bytes = "{\"ok\":true,\"data\":{}}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
        }
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private record Request(String path, String query, String bucket, String project) {
    }
}
