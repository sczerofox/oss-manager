package org.lazy.oss.integration;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.lazy.oss.TestDb;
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
import java.security.MessageDigest;
import java.util.HexFormat;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 大文件分片上传：init → chunk → status → complete；以及缺片、错片、MD5 不符、取消。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BigFileApiTest {

    private static final Path ROOT = createRoot();
    private static final byte[] CONTENT = content(1500);
    private static final int CHUNK = 512;
    private static String uploadId;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    @Order(1)
    void initAndUploadAllChunksThenComplete() throws Exception {
        JsonNode init = json(postJson("/api/big-file/init", initBody("big.bin", CONTENT, null)))
                .path("data");
        uploadId = init.path("upload_id").asString();
        assertTrue(uploadId.matches("big-[0-9a-f]{32}"), uploadId);
        assertEquals(3, init.path("total_chunks").asInt());
        assertEquals(CHUNK, init.path("chunk_size").asInt());
        assertEquals(3, init.path("missing").size());
        Path sessionDir = ROOT.resolve("temp/big-file/" + uploadId);
        assertTrue(Files.isDirectory(sessionDir.resolve("chunks")));
        assertFalse(Files.exists(sessionDir.resolve("session.json")), "v2 会话存 SQLite，不再写 session.json");
        assertEquals(1L, TestDb.queryLong(ROOT,
                "SELECT COUNT(*) FROM big_file_sessions WHERE upload_id = ?", uploadId));
        assertEquals("pet", TestDb.queryString(ROOT,
                "SELECT bucket FROM big_file_sessions WHERE upload_id = ?", uploadId));
        assertEquals("images", TestDb.queryString(ROOT,
                "SELECT project FROM big_file_sessions WHERE upload_id = ?", uploadId));
        assertEquals(0L, TestDb.queryLong(ROOT, "SELECT COUNT(*) FROM big_files"));
        assertNull(TestDb.queryString(ROOT, "SELECT last_id FROM id_counters WHERE kind = 'big_file'"));

        for (int i = 0; i < 3; i++) {
            byte[] chunk = slice(CONTENT, i, CHUNK);
            HttpResponse<String> response = uploadChunk(uploadId, i, chunk);
            assertEquals(200, response.statusCode(), response.body());
            assertEquals(i + 1, json(response).path("data").path("received_chunks").asInt());
        }

        JsonNode status = json(get("/api/big-file/status/" + uploadId)).path("data");
        assertEquals(3, status.path("received_chunks").asInt());
        assertEquals(CONTENT.length, status.path("received_bytes").asInt());
        assertEquals(0, status.path("missing").size());

        HttpResponse<String> completed = postJson("/api/big-file/complete/" + uploadId, "");
        assertEquals(200, completed.statusCode(), completed.body());
        JsonNode file = json(completed).path("data").path("file");
        assertEquals("big.bin", file.path("file_name").asString());
        assertEquals(CONTENT.length, file.path("size").asInt());
        assertEquals(md5(CONTENT), file.path("md5").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/big.bin")));
        assertArrayEquals(CONTENT, Files.readAllBytes(ROOT.resolve("repository/pet/images/big.bin")));
        assertTrue(file.path("file_id").asString().matches("oss-big-file-\\d{8}-\\d+"),
                file.path("file_id").asString());
        assertFalse(Files.exists(ROOT.resolve("temp/big-file/" + uploadId)));
        assertFalse(Files.exists(ROOT.resolve("temp/big-file")));
        assertEquals(file.path("file_id").asString(),
                TestDb.queryString(ROOT, "SELECT last_id FROM id_counters WHERE kind = 'big_file'"));
        assertEquals(1L, TestDb.queryLong(ROOT, "SELECT COUNT(*) FROM big_files"));
        assertEquals(file.path("file_id").asString(),
                TestDb.queryString(ROOT, "SELECT file_id FROM big_files"));

        assertEquals(0, json(get("/api/file/list")).path("data").path("total").asInt());
        assertEquals(1, json(get("/api/big-file/list")).path("data").path("total").asInt());
    }

    @Test
    @Order(2)
    void completeRejectsMissingChunks() throws Exception {
        String id = init("missing.bin", CONTENT);
        assertEquals(200, uploadChunk(id, 0, slice(CONTENT, 0, CHUNK)).statusCode());

        HttpResponse<String> response = postJson("/api/big-file/complete/" + id, "");
        assertEquals(400, response.statusCode());
        assertEquals("OSS-603", json(response).path("error").path("code").asString());
        assertTrue(json(response).path("error").path("message").asString().contains("缺少"));

        assertEquals(200, abort(id).statusCode());
        assertEquals(404, get("/api/big-file/status/" + id).statusCode());
    }

    @Test
    @Order(3)
    void chunkSizeMustMatch() throws Exception {
        String id = init("size.bin", CONTENT);
        HttpResponse<String> response = uploadChunk(id, 0, new byte[10]);
        assertEquals(400, response.statusCode());
        assertEquals("OSS-602", json(response).path("error").path("code").asString());
        assertEquals(200, abort(id).statusCode());
        assertFalse(Files.exists(ROOT.resolve("temp/big-file")));
    }

    @Test
    @Order(4)
    void md5MismatchKeepsChunksForRetry() throws Exception {
        String id = init("md5.bin", CONTENT, "00000000000000000000000000000000");
        for (int i = 0; i < 3; i++) {
            assertEquals(200, uploadChunk(id, i, slice(CONTENT, i, CHUNK)).statusCode());
        }
        HttpResponse<String> response = postJson("/api/big-file/complete/" + id, "");
        assertEquals(400, response.statusCode());
        assertEquals("OSS-605", json(response).path("error").path("code").asString());

        JsonNode status = json(get("/api/big-file/status/" + id)).path("data");
        assertEquals(3, status.path("received_chunks").asInt());
        assertEquals(200, abort(id).statusCode());
    }

    @Test
    @Order(5)
    void duplicateContentIsRejectedButSessionCanBeAborted() throws Exception {
        String id = init("duplicate.bin", CONTENT);
        for (int i = 0; i < 3; i++) {
            assertEquals(200, uploadChunk(id, i, slice(CONTENT, i, CHUNK)).statusCode());
        }
        HttpResponse<String> response = postJson("/api/big-file/complete/" + id, "");
        assertEquals(409, response.statusCode());
        assertEquals("OSS-304", json(response).path("error").path("code").asString());
        assertEquals(200, abort(id).statusCode());
    }

    @Test
    @Order(6)
    void abortRequiresForceAndTime() throws Exception {
        String id = init("cancel.bin", CONTENT);
        HttpResponse<String> noTime = send("DELETE", "/api/big-file/abort/" + id + "?force=true", null);
        assertEquals(400, noTime.statusCode());
        assertEquals("OSS-001", json(noTime).path("error").path("code").asString());

        HttpResponse<String> noForce = send("DELETE",
                "/api/big-file/abort/" + id + "?force=false&time=20261213000000", null);
        assertEquals(400, noForce.statusCode());
        assertEquals("OSS-001", json(noForce).path("error").path("code").asString());

        assertEquals(200, abort(id).statusCode());
        assertEquals(404, get("/api/big-file/status/" + id).statusCode());
    }

    @Test
    @Order(7)
    void initValidatesFileNameAndSize() throws Exception {
        HttpResponse<String> noName = postJson("/api/big-file/init",
                mapper.writeValueAsString(java.util.Map.of("size", 10)));
        assertEquals(400, noName.statusCode());

        HttpResponse<String> noSize = postJson("/api/big-file/init",
                mapper.writeValueAsString(java.util.Map.of("file_name", "x.bin")));
        assertEquals(400, noSize.statusCode());
    }

    @Test
    @Order(8)
    void sessionsShowsActiveSessions() throws Exception {
        String id = init("list.bin", CONTENT);
        JsonNode data = json(get("/api/big-file/sessions?page=1&size=10")).path("data");
        assertTrue(data.path("total").asInt() >= 1);
        boolean found = false;
        for (JsonNode item : data.path("records")) {
            found |= id.equals(item.path("upload_id").asString());
        }
        assertTrue(found);
        assertEquals(200, abort(id).statusCode());
    }

    @Test
    @Order(9)
    void completedBigFileCanBeShared() throws Exception {
        String body = mapper.writeValueAsString(java.util.Map.of("file_name", "big.bin"));
        JsonNode created = json(postJson("/api/share/add", body)).path("data");
        String token = created.path("token").asString();
        assertFalse(token.isBlank());

        byte[] downloaded = client.send(HttpRequest.newBuilder(
                        uri("/api/share/s/" + token)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray()).body();
        assertArrayEquals(CONTENT, downloaded);
    }

    @Test
    @Order(10)
    void chunkSizeLimitIsTenMegabytes() throws Exception {
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("file_name", "limit.bin");
        body.put("size", 100);
        body.put("chunk_size", 10 * 1024 * 1024);
        HttpResponse<String> accepted = postJson("/api/big-file/init",
                mapper.writeValueAsString(body));
        assertEquals(200, accepted.statusCode(), accepted.body());
        String id = json(accepted).path("data").path("upload_id").asString();
        assertEquals(1, json(accepted).path("data").path("total_chunks").asInt());
        assertEquals(200, abort(id).statusCode());

        body.put("chunk_size", 10 * 1024 * 1024 + 1);
        HttpResponse<String> rejected = postJson("/api/big-file/init",
                mapper.writeValueAsString(body));
        assertEquals(400, rejected.statusCode(), rejected.body());
        assertEquals("OSS-602", json(rejected).path("error").path("code").asString());
        assertTrue(json(rejected).path("error").path("message").asString().contains("10MB"));
        assertFalse(Files.exists(ROOT.resolve("temp/big-file")));
    }

    @Test
    @Order(11)
    void listSupportsSortAndSearch() throws Exception {
        JsonNode all = json(get("/api/big-file/list?page=1&size=10")).path("data");
        assertEquals(1, all.path("total").asInt());
        assertEquals("name", all.path("sort").asString());
        assertTrue(all.path("search").isMissingNode() || all.path("search").isNull());

        JsonNode searched = json(get("/api/big-file/list?search=BIG&sort=size")).path("data");
        assertEquals(1, searched.path("total").asInt());
        assertEquals("BIG", searched.path("search").asString());
        assertEquals("big.bin", searched.path("records").get(0).path("file_name").asString());

        HttpResponse<String> invalid = get("/api/big-file/list?sort=bad");
        assertEquals(400, invalid.statusCode());
        assertEquals("OSS-001", json(invalid).path("error").path("code").asString());
    }

    private String init(String fileName, byte[] content) throws Exception {
        return init(fileName, content, null);
    }

    private String init(String fileName, byte[] content, String md5) throws Exception {
        HttpResponse<String> response = postJson("/api/big-file/init", initBody(fileName, content, md5));
        assertEquals(200, response.statusCode(), response.body());
        return json(response).path("data").path("upload_id").asString();
    }

    private String initBody(String fileName, byte[] content, String md5) throws Exception {
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("file_name", fileName);
        body.put("size", content.length);
        body.put("chunk_size", CHUNK);
        if (md5 != null) {
            body.put("md5", md5);
        }
        return mapper.writeValueAsString(body);
    }

    private HttpResponse<String> uploadChunk(String id, int index, byte[] bytes) throws Exception {
        String boundary = "----oss" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        write(body, "--" + boundary + "\r\n");
        write(body, "Content-Disposition: form-data; name=\"file\"; filename=\"chunk.bin\"\r\n");
        write(body, "Content-Type: application/octet-stream\r\n\r\n");
        body.write(bytes);
        write(body, "\r\n--" + boundary + "--\r\n");

        HttpRequest request = HttpRequest.newBuilder(uri("/api/big-file/chunk/" + id + "/" + index))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri("/api/big-file/chunk/" + id + "/" + index))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary);
        TestAuth.apply(builder, client, mapper, port);
        request = builder.POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> abort(String id) throws Exception {
        return send("DELETE", "/api/big-file/abort/" + id
                + "?force=true&time=20261213000000", null);
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path));
        TestAuth.apply(builder, client, mapper, port);
        return client.send(builder.GET().build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> postJson(String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json");
        TestAuth.apply(builder, client, mapper, port);
        return client.send(builder.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path));
        TestAuth.apply(builder, client, mapper, port);
        if ("DELETE".equals(method)) {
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

    private static byte[] content(int size) {
        byte[] bytes = new byte[size];
        for (int i = 0; i < size; i++) {
            bytes[i] = (byte) (i % 251);
        }
        return bytes;
    }

    private static byte[] slice(byte[] bytes, int index, int chunkSize) {
        int from = index * chunkSize;
        int to = Math.min(bytes.length, from + chunkSize);
        return java.util.Arrays.copyOfRange(bytes, from, to);
    }

    private static String md5(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-big-file-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
