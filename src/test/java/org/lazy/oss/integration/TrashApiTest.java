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

/** 回收站 HTTP 全链路（trash_id 模型）：删除 → 列表/详情 → 恢复 → 永久删除 / 清空 / 恢复冲突。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TrashApiTest {

    private static final Path ROOT = createRoot();
    private static String firstTrashId;
    private static String firstFileId;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-trash-api-");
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
    void deletedFileAppearsInTrash() throws Exception {
        JsonNode uploaded = json(upload("a.txt", "trash me")).path("data");
        firstFileId = uploaded.path("file_id").asString();
        assertEquals(200, send("DELETE", "/api/file/delete/a.txt").statusCode());

        JsonNode trash = json(get("/api/trash/list?page=1&size=10")).path("data");
        assertEquals(1, trash.path("total").asInt());
        JsonNode entry = trash.path("records").get(0);
        firstTrashId = entry.path("trash_id").asString();
        assertTrue(firstTrashId.matches("oss-trash-\\d{8}-\\d+"), firstTrashId);
        assertEquals("file", entry.path("type").asString());
        assertEquals("a.txt", entry.path("name").asString());
        assertEquals(firstFileId, entry.path("file_id").asString());
        assertTrue(entry.path("present").asBoolean());

        assertEquals(firstTrashId, json(get("/api/trash/info/" + firstTrashId)).path("data").path("trash_id").asString());
    }

    @Test
    @Order(2)
    void restoreMovesFileBack() throws Exception {
        HttpResponse<String> response = send("POST", "/api/trash/restore/" + firstTrashId);
        assertEquals(200, response.statusCode(), response.body());

        assertEquals(0, json(get("/api/trash/list")).path("data").path("total").asInt());
        assertEquals(1, json(get("/api/file/list")).path("data").path("total").asInt());
        assertEquals(200, get("/api/file/download/a.txt").statusCode());
    }

    @Test
    @Order(3)
    void permanentDeleteNeedsForce() throws Exception {
        assertEquals(200, send("DELETE", "/api/file/delete/a.txt").statusCode());
        String trashId = trashIdOf("a.txt");

        HttpResponse<String> withoutForce = send("DELETE", "/api/trash/delete/" + trashId + "?time=20261213000001");
        assertEquals(400, withoutForce.statusCode());
        assertEquals("OSS-016", json(withoutForce).path("error").path("code").asString());

        HttpResponse<String> deleted = send("DELETE", "/api/trash/delete/" + trashId
                + "?force=true&time=20261213000001");
        assertEquals(200, deleted.statusCode(), deleted.body());
        assertTrue(json(deleted).path("data").path("is_delete").asBoolean());
        assertEquals("已删除：文件 --- a.txt", json(deleted).path("data").path("message").asString());
        JsonNode tombstone = json(get("/api/trash/info/" + trashId)).path("data");
        assertTrue(tombstone.path("is_delete").asBoolean());
        assertFalse(tombstone.path("present").asBoolean());
        assertFalse(Files.exists(ROOT.resolve("trash/.files/pet/images/" + firstFileId + "/a.txt")));
    }

    @Test
    @Order(4)
    void emptyNeedsForce() throws Exception {
        upload("b.txt", "empty one");
        upload("c.txt", "empty two");
        assertEquals(200, send("DELETE", "/api/file/delete/b.txt").statusCode());
        assertEquals(200, send("DELETE", "/api/file/delete/c.txt").statusCode());

        HttpResponse<String> withoutForce = send("DELETE", "/api/trash/empty?time=20261213000001");
        assertEquals(400, withoutForce.statusCode());
        assertEquals("OSS-016", json(withoutForce).path("error").path("code").asString());

        HttpResponse<String> done = send("DELETE", "/api/trash/empty?force=true&time=20261213000001");
        assertEquals(200, done.statusCode(), done.body());
        assertEquals(0, json(get("/api/trash/list?page=1&size=100")).path("data").path("total").asInt());
    }

    @Test
    @Order(5)
    void restoreConflictDoesNotOverwrite() throws Exception {
        upload("d.txt", "old");
        assertEquals(200, send("DELETE", "/api/file/delete/d.txt").statusCode());
        String trashId = trashIdOf("d.txt");
        assertEquals(200, upload("d.txt", "new").statusCode());

        HttpResponse<String> restore = send("POST", "/api/trash/restore/" + trashId);
        assertEquals(409, restore.statusCode());
        assertEquals("OSS-401", json(restore).path("error").path("code").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/d.txt")));
        JsonNode active = activeEntry("d.txt");
        assertFalse(active.path("is_delete").asBoolean());
    }

    @Test
    @Order(6)
    void emptyAcceptsGetAlias() throws Exception {
        upload("e.txt", "alias");
        assertEquals(200, send("DELETE", "/api/file/delete/e.txt").statusCode());

        HttpResponse<String> response = get("/api/trash/empty?force=true&time=20261213000001");
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(json(response).path("data").path("files").asInt() >= 1);
    }

    private JsonNode activeEntry(String name) throws Exception {
        for (JsonNode entry : json(get("/api/trash/list?page=1&size=100")).path("data").path("records")) {
            if (name.equals(entry.path("name").asString())
                    && !entry.path("is_delete").asBoolean()) {
                return entry;
            }
        }
        throw new IllegalStateException("active trash entry not found: " + name);
    }

    private String trashIdOf(String name) throws Exception {
        for (JsonNode entry : json(get("/api/trash/list?page=1&size=100")).path("data").path("records")) {
            if (name.equals(entry.path("name").asString())
                    && !entry.path("is_delete").asBoolean()) {
                return entry.path("trash_id").asString();
            }
        }
        throw new IllegalStateException("trash entry not found: " + name);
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
