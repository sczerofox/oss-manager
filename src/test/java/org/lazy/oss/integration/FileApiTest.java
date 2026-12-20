package org.lazy.oss.integration;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 真起服务、真走 multipart：上传 → 列表/分页 → 预览/下载 → 删除 → 同名重传。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FileApiTest {

    private static final Path ROOT = createRoot();
    private static final byte[] CONTENT = "hello file api".getBytes(StandardCharsets.UTF_8);
    private static String fileId;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-file-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    @Order(1)
    void uploadStoresFileAndRecord() throws Exception {
        HttpResponse<String> response = upload("a.txt", CONTENT);
        assertEquals(200, response.statusCode(), response.body());

        JsonNode data = json(response).path("data");
        fileId = data.path("file_id").asString();
        assertTrue(fileId.matches("oss-file-\\d{8}-\\d+"));
        assertEquals("a.txt", data.path("file_name").asString());
        assertEquals("pet", data.path("bucket").asString());
        assertEquals("images", data.path("project").asString());
        assertEquals(CONTENT.length, data.path("size").asInt());
        assertEquals(".txt", data.path("extension").asString());
        assertEquals("text", data.path("file_type").asString());
        assertEquals("http://localhost:" + port + "/api/file/preview/a.txt", data.path("preview_url").asString());
        assertEquals("http://localhost:" + port + "/api/file/download/a.txt", data.path("download_url").asString());

        Path onDisk = ROOT.resolve("repository/pet/images/a.txt");
        assertTrue(Files.isRegularFile(onDisk));
        assertArrayEquals(CONTENT, Files.readAllBytes(onDisk));
    }

    @Test
    @Order(2)
    void listGetDownloadAndPreview() throws Exception {
        JsonNode list = json(get("/api/file/list?page=1&size=20")).path("data");
        assertEquals(1, list.path("total").asInt());
        assertEquals(1, list.path("page").asInt());
        assertEquals(20, list.path("size").asInt());
        assertEquals(1, list.path("records").size());
        assertEquals("a.txt", list.path("records").get(0).path("file_name").asString());

        JsonNode byName = json(get("/api/file/info/a.txt")).path("data");
        assertEquals(fileId, byName.path("file_id").asString());

        HttpResponse<byte[]> download = getBytes("/api/file/download/a.txt");
        assertEquals(200, download.statusCode());
        assertArrayEquals(CONTENT, download.body());

        HttpResponse<byte[]> preview = getBytes("/api/file/preview/a.txt");
        assertEquals(200, preview.statusCode());
        assertTrue(preview.headers().firstValue("Content-Type").orElse("").startsWith("text/plain"),
                preview.headers().firstValue("Content-Type").orElse(""));
        assertArrayEquals(CONTENT, preview.body());
    }

    @Test
    @Order(3)
    void duplicateContentIsRejected() throws Exception {
        HttpResponse<String> response = upload("b.txt", CONTENT);
        assertEquals(409, response.statusCode());
        assertEquals("OSS-304", json(response).path("error").path("code").asString());
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/b.txt")));
    }

    @Test
    @Order(4)
    void sameNameDifferentContentIsRejected() throws Exception {
        HttpResponse<String> response = upload("a.txt", "other".getBytes(StandardCharsets.UTF_8));
        assertEquals(409, response.statusCode());
        assertEquals("OSS-105", json(response).path("error").path("code").asString());
    }

    @Test
    @Order(5)
    void listIsPaginated() throws Exception {
        assertEquals(200, upload("b.txt", "bbb".getBytes(StandardCharsets.UTF_8)).statusCode());
        assertEquals(200, upload("c.txt", "ccc".getBytes(StandardCharsets.UTF_8)).statusCode());

        JsonNode first = json(get("/api/file/list?page=1&size=2")).path("data");
        assertEquals(3, first.path("total").asInt());
        assertEquals(2, first.path("total_pages").asInt());
        assertEquals(2, first.path("records").size());

        JsonNode second = json(get("/api/file/list?page=2&size=2")).path("data");
        assertEquals(1, second.path("records").size());

        JsonNode empty = json(get("/api/file/list?page=3&size=2")).path("data");
        assertEquals(0, empty.path("records").size());
    }

    @Test
    @Order(6)
    void deleteMovesFileToTrash() throws Exception {
        HttpResponse<String> response = send("DELETE", "/api/file/delete/a.txt", null);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("已删除：文件 --- a.txt", json(response).path("data").path("message").asString());

        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/a.txt")));
        assertTrue(Files.isRegularFile(ROOT.resolve("trash/.files/pet/images/" + fileId + "/a.txt")));
        assertEquals(404, get("/api/file/info/a.txt").statusCode());
        assertEquals(2, json(get("/api/file/list")).path("data").path("total").asInt());
    }

    @Test
    @Order(12)
    void videoPreviewSupportsRange() throws Exception {
        byte[] bytes = new byte[4096];
        java.util.Arrays.fill(bytes, (byte) 0x5a);
        assertEquals(200, upload("clip.mp4", bytes).statusCode());

        HttpRequest.Builder fullBuilder = HttpRequest.newBuilder(uri("/api/file/preview/clip.mp4"));
        TestAuth.apply(fullBuilder, client, mapper, port);
        HttpResponse<byte[]> full = client.send(fullBuilder.GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, full.statusCode());
        assertTrue(full.headers().firstValue("Content-Type").orElse("").startsWith("video/mp4"));
        assertEquals("bytes", full.headers().firstValue("Accept-Ranges").orElse(""));
        assertEquals(4096, full.body().length);

        HttpRequest.Builder partialBuilder = HttpRequest.newBuilder(uri("/api/file/preview/clip.mp4"))
                .header("Range", "bytes=0-99");
        TestAuth.apply(partialBuilder, client, mapper, port);
        HttpResponse<byte[]> partial = client.send(partialBuilder.GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(206, partial.statusCode());
        assertEquals(100, partial.body().length);
        assertEquals("bytes 0-99/4096", partial.headers().firstValue("Content-Range").orElse(""));
    }

    @Test
    @Order(13)
    void fileInfoEndpoint() throws Exception {
        HttpResponse<String> uploaded = upload("info.txt", "info body".getBytes(StandardCharsets.UTF_8));
        assertEquals(200, uploaded.statusCode());
        String fileId = json(uploaded).path("data").path("file_id").asString();

        HttpResponse<String> info = get("/api/file/info/" + fileId);
        assertEquals(200, info.statusCode(), info.body());
        assertEquals("info.txt", json(info).path("data").path("file_name").asString());
    }

    @Test
    @Order(7)
    void unsafeNameIsRejected() throws Exception {
        HttpResponse<String> response = upload("../evil.txt", "x".getBytes(StandardCharsets.UTF_8));
        assertEquals(400, response.statusCode());
        assertEquals("OSS-102", json(response).path("error").path("code").asString());
        assertFalse(Files.exists(ROOT.resolve("repository/pet/evil.txt")));
    }

    @Test
    @Order(8)
    void previewRejectsUnsupportedType() throws Exception {
        assertEquals(200, upload("x.zip", "PK-zip".getBytes(StandardCharsets.UTF_8)).statusCode());

        HttpResponse<String> response = get("/api/file/preview/x.zip");
        assertEquals(415, response.statusCode());
        assertEquals("OSS-701", json(response).path("error").path("code").asString());
    }

    @Test
    @Order(9)
    void canReuploadSameNameAfterDelete() throws Exception {
        HttpResponse<String> reupload = upload("a.txt", CONTENT);
        assertEquals(200, reupload.statusCode(), reupload.body());
        String secondId = json(reupload).path("data").path("file_id").asString();
        assertFalse(secondId.equals(fileId));

        assertEquals(200, send("DELETE", "/api/file/delete/a.txt", null).statusCode());
        assertTrue(Files.isRegularFile(ROOT.resolve("trash/.files/pet/images/" + fileId + "/a.txt")));
        assertTrue(Files.isRegularFile(ROOT.resolve("trash/.files/pet/images/" + secondId + "/a.txt")));
    }

    @Test
    @Order(10)
    void fileUrlsUseEncodedFileName() throws Exception {
        byte[] bytes = "space name".getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> response = upload("my file.txt", bytes);
        assertEquals(200, response.statusCode(), response.body());

        String previewUrl = json(response).path("data").path("preview_url").asString();
        assertTrue(previewUrl.endsWith("/api/file/preview/my file.txt"), previewUrl);

        // 客户端会编码；服务端（Tomcat）解一次，jar 内再兜底解一次
        HttpResponse<byte[]> preview = getBytes("/api/file/preview/my%20file.txt");
        assertEquals(200, preview.statusCode());
        assertArrayEquals(bytes, preview.body());

        HttpResponse<byte[]> doubleEncoded = getBytes("/api/file/preview/my%2520file.txt");
        assertEquals(200, doubleEncoded.statusCode());
    }

    private HttpResponse<String> upload(String fileName, byte[] bytes) throws Exception {
        String boundary = "----oss" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        write(body, "--" + boundary + "\r\n");
        write(body, "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n");
        write(body, "Content-Type: application/octet-stream\r\n\r\n");
        body.write(bytes);
        write(body, "\r\n--" + boundary + "--\r\n");

        HttpRequest request = HttpRequest.newBuilder(uri("/api/file/upload"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri("/api/file/upload"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary);
        TestAuth.apply(builder, client, mapper, port);
        request = builder.POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send("GET", path, null);
    }

    private HttpResponse<byte[]> getBytes(String path) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path));
        TestAuth.apply(builder, client, mapper, port);
        return client.send(builder.GET().build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path));
        TestAuth.apply(builder, client, mapper, port);
        if ("GET".equals(method)) {
            builder.GET();
        } else if ("DELETE".equals(method)) {
            builder.DELETE();
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private JsonNode json(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
