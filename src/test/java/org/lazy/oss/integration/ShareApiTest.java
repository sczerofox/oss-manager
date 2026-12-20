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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 分享链接 HTTP 链路：创建 → 列表/详情 → 公开下载计数 → 失效。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ShareApiTest {

    private static final Path ROOT = createRoot();
    private static String shareId;
    private static String shareUrl;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-share-api-");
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
    void createShare() throws Exception {
        String fileId = json(upload("share.txt", "share content")).path("data").path("file_id").asString();

        HttpResponse<String> created = post("/api/share/add",
                "{\"file_id\":\"" + fileId + "\",\"expire_days\":7,\"max_downloads\":2}");
        assertEquals(200, created.statusCode(), created.body());
        JsonNode data = json(created).path("data");
        shareId = data.path("share_id").asString();
        shareUrl = data.path("share_url").asString();
        assertTrue(shareId.matches("oss-share-\\d{8}-\\d+"), shareId);
        assertTrue(shareUrl.contains("/api/share/s/"), shareUrl);
        assertEquals("share.txt", data.path("file_name").asString());
        assertEquals(2, data.path("max_download_count").asInt());

        JsonNode list = json(get("/api/share/list?page=1&size=10")).path("data");
        assertEquals(1, list.path("total").asInt());
        assertEquals(shareId, list.path("records").get(0).path("share_id").asString());

        JsonNode info = json(get("/api/share/info/" + shareId)).path("data");
        assertTrue(info.path("is_valid").asBoolean());
        assertEquals(0, info.path("download_count").asInt());
    }

    @Test
    @Order(2)
    void publicDownloadCountsAndLimits() throws Exception {
        HttpResponse<byte[]> first = client.send(HttpRequest.newBuilder(URI.create(shareUrl)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, first.statusCode());
        assertEquals("share content", new String(first.body(), StandardCharsets.UTF_8));
        assertTrue(first.headers().firstValue("Content-Disposition").orElse("").contains("attachment"));

        assertEquals(1, json(get("/api/share/info/" + shareId)).path("data").path("download_count").asInt());

        assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(shareUrl)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray()).statusCode());

        HttpResponse<String> third = send("GET", URI.create(shareUrl).getPath());
        assertEquals(410, third.statusCode());
        assertEquals("OSS-502", json(third).path("error").path("code").asString());
    }

    @Test
    @Order(3)
    void deleteRequiresForceAndTime() throws Exception {
        HttpResponse<String> noTime = send("DELETE", "/api/share/delete/" + shareId);
        assertEquals(400, noTime.statusCode());
        assertEquals("OSS-001", json(noTime).path("error").path("code").asString());

        HttpResponse<String> deleted = send("DELETE",
                "/api/share/delete/" + shareId + "?force=true&time=20261213000001");
        assertEquals(200, deleted.statusCode(), deleted.body());
        assertFalse(json(deleted).path("data").path("is_valid").asBoolean());

        assertEquals(0, json(get("/api/share/list")).path("data").path("total").asInt());
        assertFalse(json(get("/api/share/info/" + shareId)).path("data").path("is_valid").asBoolean());

        HttpResponse<String> gone = send("GET", "/api/share/s/" + json(get("/api/share/info/" + shareId))
                .path("data").path("token").asString());
        assertEquals(404, gone.statusCode());
        assertEquals("OSS-500", json(gone).path("error").path("code").asString());
    }

    @Test
    @Order(4)
    void expiredShareReturns410() throws Exception {
        String fileId = json(upload("expired.txt", "expired content"))
                .path("data").path("file_id").asString();
        HttpResponse<String> created = post("/api/share/add",
                "{\"file_id\":\"" + fileId + "\",\"expire_days\":1,\"max_downloads\":0}");
        JsonNode data = json(created).path("data");
        String token = data.path("token").asString();
        String expireTime = data.path("expire_time").asString();

        Path shareFile = ROOT.resolve("data/share.json");
        String json = Files.readString(shareFile, StandardCharsets.UTF_8);
        json = json.replace("\"expire_time\": \"" + expireTime + "\"",
                "\"expire_time\": \"2000-01-01T00:00:00\"");
        Files.writeString(shareFile, json, StandardCharsets.UTF_8);

        HttpResponse<String> response = send("GET", "/api/share/s/" + token);
        assertEquals(410, response.statusCode());
        assertEquals("OSS-501", json(response).path("error").path("code").asString());
    }

    private HttpResponse<String> upload(String fileName, String content) throws Exception {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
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
        return send("GET", path);
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json");
        TestAuth.apply(builder, client, mapper, port);
        return client.send(builder.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> send(String method, String path) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path));
        TestAuth.apply(builder, client, mapper, port);
        if ("GET".equals(method)) {
            builder.GET();
        } else if ("POST".equals(method)) {
            builder.POST(HttpRequest.BodyPublishers.noBody());
        } else {
            builder.DELETE();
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
