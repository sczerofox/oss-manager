package org.lazy.oss.integration;

import org.junit.jupiter.api.Test;
import org.lazy.oss.TestDb;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 扫描当前项目目录导入孤立文件：口令确认、导入计数、同名/MD5 去重、子目录跳过、重复扫描幂等。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FileScanApiTest {

    private static final Path ROOT = createRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void scanRequiresPasswordAndImportsOrphanFilesOnly() throws Exception {
        String token = TestAuth.token(client, mapper, port);
        Path projectDir = ROOT.resolve("repository/pet/images");
        assertTrue(Files.isDirectory(projectDir));

        // 先正常上传一个已入库文件
        byte[] indexed = "indexed content".getBytes(StandardCharsets.UTF_8);
        HttpResponse<String> uploaded = upload("indexed.txt", indexed, token);
        assertEquals(200, uploaded.statusCode(), uploaded.body());

        // 手工放进项目目录：2 个孤立文件 + 1 个内容与已入库文件相同的文件 + 1 个子目录
        Files.writeString(projectDir.resolve("orphan-a.txt"), "orphan a content", StandardCharsets.UTF_8);
        Files.writeString(projectDir.resolve("orphan-b.jpg"), "orphan b bytes", StandardCharsets.UTF_8);
        Files.write(projectDir.resolve("dup-of-indexed.txt"), indexed);
        Files.createDirectories(projectDir.resolve("subdir"));

        // 未带 token → 401 OSS-018
        HttpResponse<String> noToken = scan("{\"password\":\"123456\"}", null);
        assertEquals(401, noToken.statusCode(), noToken.body());
        assertEquals("OSS-018", json(noToken).path("error").path("code").asString());

        // 空口令 → 400 OSS-001；错误口令 → 401 OSS-020，均不能导入
        HttpResponse<String> empty = scan("{}", token);
        assertEquals(400, empty.statusCode(), empty.body());
        assertEquals("OSS-001", json(empty).path("error").path("code").asString());
        HttpResponse<String> wrong = scan("{\"password\":\"wrong-password\"}", token);
        assertEquals(401, wrong.statusCode(), wrong.body());
        assertEquals("OSS-020", json(wrong).path("error").path("code").asString());
        assertEquals(1L, TestDb.queryLong(ROOT, "SELECT COUNT(*) FROM files"),
                "口令确认失败不应导入任何文件");

        // 正确口令：只导入 2 个新的孤立文件
        HttpResponse<String> scanned = scan("{\"password\":\"123456\"}", token);
        assertEquals(200, scanned.statusCode(), scanned.body());
        JsonNode data = json(scanned).path("data");
        assertEquals("pet", data.path("bucket").asString());
        assertEquals("images", data.path("project").asString());
        assertEquals(5, data.path("scanned").asInt(), data.toString());
        assertEquals(2, data.path("imported").asInt(), data.toString());
        assertEquals(3, data.path("skipped").asInt(), data.toString());

        Set<String> skippedNames = new HashSet<>();
        for (JsonNode skipped : data.path("skipped_items")) {
            skippedNames.add(skipped.path("file_name").asString());
            assertFalse(skipped.path("reason").asString().isBlank(), skipped.toString());
        }
        assertEquals(Set.of("indexed.txt", "dup-of-indexed.txt", "subdir"), skippedNames);

        assertEquals(3L, TestDb.queryLong(ROOT, "SELECT COUNT(*) FROM files"));
        assertEquals(3L, TestDb.queryLong(ROOT,
                "SELECT COUNT(*) FROM files WHERE file_id LIKE 'oss-file-%' AND is_trash = 0 "
                        + "AND bucket = 'pet' AND project = 'images'"));

        JsonNode info = json(get("/api/file/info/orphan-a.txt", token)).path("data");
        assertEquals("orphan-a.txt", info.path("file_name").asString());
        assertEquals(16, info.path("size").asInt());
        assertEquals(".txt", info.path("extension").asString());
        assertEquals("text", info.path("file_type").asString());
        assertEquals("pet", info.path("bucket").asString());
        assertEquals("images", info.path("project").asString());
        assertTrue(info.path("file_id").asString().matches("oss-file-\\d{8}-\\d+"));

        HttpResponse<byte[]> preview = getBytes("/api/file/preview/orphan-b.jpg", token);
        assertEquals(200, preview.statusCode());
        assertEquals("orphan b bytes", new String(preview.body(), StandardCharsets.UTF_8));
        assertTrue(Files.isRegularFile(projectDir.resolve("orphan-a.txt")),
                "扫描只补元数据，不移动磁盘文件");

        // 再次扫描：全部跳过，不重复导入
        JsonNode second = json(scan("{\"password\":\"123456\"}", token)).path("data");
        assertEquals(5, second.path("scanned").asInt());
        assertEquals(0, second.path("imported").asInt());
        assertEquals(5, second.path("skipped").asInt());
        assertEquals(3L, TestDb.queryLong(ROOT, "SELECT COUNT(*) FROM files"));

        // 其他项目目录里的文件不会被扫描（只扫描当前桶 + 当前项目）
        Path otherDir = ROOT.resolve("repository/pet/other");
        Files.createDirectories(otherDir);
        Files.writeString(otherDir.resolve("other-only.txt"), "other project", StandardCharsets.UTF_8);
        JsonNode third = json(scan("{\"password\":\"123456\"}", token)).path("data");
        assertEquals(0, third.path("imported").asInt());
        assertTrue(Files.isRegularFile(otherDir.resolve("other-only.txt")));
        assertEquals(0L, TestDb.queryLong(ROOT,
                "SELECT COUNT(*) FROM files WHERE project = 'other'"));
    }

    private HttpResponse<String> scan(String body, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri("/api/file/scan"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (token != null) {
            builder.header("X-OSS-Token", token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> upload(String fileName, byte[] bytes, String token) throws Exception {
        String boundary = "----ossScan" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        write(body, "--" + boundary + "\r\n");
        write(body, "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n");
        write(body, "Content-Type: application/octet-stream\r\n\r\n");
        body.write(bytes);
        write(body, "\r\n--" + boundary + "--\r\n");
        HttpRequest request = HttpRequest.newBuilder(uri("/api/file/upload"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .header("X-OSS-Token", token)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .header("X-OSS-Token", token).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<byte[]> getBytes(String path, String token) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(uri(path))
                .header("X-OSS-Token", token).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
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

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-file-scan-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
