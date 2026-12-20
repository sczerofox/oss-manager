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
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 桶 / 项目删除到回收站 + 按 trash_id 恢复的 HTTP 链路。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BucketProjectTrashApiTest {

    private static final Path ROOT = createRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-bucket-trash-");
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
    void projectDeleteAndRestore() throws Exception {
        assertEquals(200, post("/api/bucket/add", "{\"name\":\"work\"}").statusCode());
        assertEquals(200, post("/api/bucket/use/work", "{}").statusCode());
        assertEquals(200, post("/api/project/add", "{\"name\":\"docs\"}").statusCode());
        assertEquals(200, post("/api/project/use/docs", "{}").statusCode());
        assertEquals(200, upload("a.txt", "project content").statusCode());

        HttpResponse<String> noTime = send("DELETE", "/api/project/delete/docs");
        assertEquals(400, noTime.statusCode());
        assertEquals("OSS-001", json(noTime).path("error").path("code").asString());

        HttpResponse<String> noForce = send("DELETE", "/api/project/delete/docs?time=20261213000001");
        assertEquals(400, noForce.statusCode());
        assertEquals("OSS-016", json(noForce).path("error").path("code").asString());

        HttpResponse<String> deleted = send("DELETE", "/api/project/delete/docs?force=true&time=20261213000001");
        assertEquals(200, deleted.statusCode(), deleted.body());
        assertEquals("已删除：项目 --- docs", json(deleted).path("data").path("message").asString());
        String trashId = json(deleted).path("data").path("trash_id").asString();
        assertTrue(trashId.startsWith("oss-trash-"));

        JsonNode entry = trashEntry(trashId);
        assertEquals("project", entry.path("type").asString());
        assertEquals("docs", entry.path("name").asString());
        assertEquals("work", entry.path("bucket").asString());

        HttpResponse<String> noForceRestore = post("/api/trash/restore/" + trashId, "{}");
        assertEquals(400, noForceRestore.statusCode());
        assertEquals("OSS-016", json(noForceRestore).path("error").path("code").asString());

        HttpResponse<String> restored = post("/api/trash/restore/" + trashId + "?force=true", "{}");
        assertEquals(200, restored.statusCode(), restored.body());
        assertEquals("project", json(restored).path("data").path("type").asString());

        assertEquals(200, post("/api/project/use/docs", "{}").statusCode());
        assertEquals(200, get("/api/file/download/a.txt").statusCode());
    }

    @Test
    @Order(2)
    void bucketDeleteAndRestore() throws Exception {
        HttpResponse<String> noTime = send("DELETE", "/api/bucket/delete/work");
        assertEquals(400, noTime.statusCode());
        assertEquals("OSS-001", json(noTime).path("error").path("code").asString());

        HttpResponse<String> deleted = send("DELETE", "/api/bucket/delete/work?force=true&time=20261213000001");
        assertEquals(200, deleted.statusCode(), deleted.body());
        assertEquals("已删除：桶 --- work", json(deleted).path("data").path("message").asString());
        String trashId = json(deleted).path("data").path("trash_id").asString();

        JsonNode entry = trashEntry(trashId);
        assertEquals("bucket", entry.path("type").asString());
        assertEquals("work", entry.path("name").asString());

        HttpResponse<String> noBucket = post("/api/project/add", "{\"name\":\"docs\"}");
        assertEquals(400, noBucket.statusCode());
        assertEquals("OSS-305", json(noBucket).path("error").path("code").asString());

        HttpResponse<String> noForceRestore = post("/api/trash/restore/" + trashId, "{}");
        assertEquals(400, noForceRestore.statusCode());
        assertEquals("OSS-016", json(noForceRestore).path("error").path("code").asString());

        HttpResponse<String> restored = post("/api/trash/restore/" + trashId + "?force=true", "{}");
        assertEquals(200, restored.statusCode(), restored.body());
        assertEquals("bucket", json(restored).path("data").path("type").asString());

        assertEquals(200, post("/api/bucket/use/work", "{}").statusCode());
        assertEquals(200, post("/api/project/use/docs", "{}").statusCode());
        assertEquals(200, get("/api/file/download/a.txt").statusCode());
    }

    private JsonNode trashEntry(String trashId) throws Exception {
        return json(get("/api/trash/info/" + trashId)).path("data");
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
