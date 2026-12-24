package org.lazy.oss.integration;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.RemoteFileDownloader;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** URL 上传集成测试：本地 HTTP 服务模拟远端，覆盖文件名推断、显式文件名、重定向和错误处理。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class UrlUploadApiTest {

    private static final Path ROOT = createRoot();
    private static final HttpServer REMOTE = startRemote();
    private static String remoteBase;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    @Value("${local.server.port}")
    private int port;

    @Autowired
    private RemoteFileDownloader downloader;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @AfterAll
    static void stopRemote() {
        REMOTE.stop(0);
    }

    @Test
    void infersRawFileNameAndStoresAsNormalFile() throws Exception {
        HttpResponse<String> response = postUrl(
                remoteBase + "/files/a%20b.txt", null);
        assertEquals(200, response.statusCode(), response.body());

        JsonNode data = json(response).path("data");
        assertTrue(data.path("file_id").asString().matches("oss-file-\\d{8}-\\d+"));
        assertEquals("a b.txt", data.path("file_name").asString());
        assertEquals("url content a b".getBytes(StandardCharsets.UTF_8).length, data.path("size").asInt());
        assertEquals(md5("url content a b".getBytes(StandardCharsets.UTF_8)), data.path("md5").asString());
        assertEquals("http://localhost:" + port + "/api/file/preview/a b.txt",
                data.path("preview_url").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/a b.txt")));

        JsonNode list = json(get("/api/file/list?page=1&size=100")).path("data");
        boolean inNormalList = false;
        for (JsonNode record : list.path("records")) {
            if ("a b.txt".equals(record.path("file_name").asString())) {
                inNormalList = true;
            }
        }
        assertTrue(inNormalList);

        JsonNode bigList = json(get("/api/big-file/list")).path("data");
        assertEquals(0, bigList.path("records").size());
    }

    @Test
    void explicitNameOverridesUrlName() throws Exception {
        HttpResponse<String> response = postUrl(
                remoteBase + "/files/custom.dat", "custom name.bin");
        assertEquals(200, response.statusCode(), response.body());
        JsonNode data = json(response).path("data");
        assertEquals("custom name.bin", data.path("file_name").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/custom name.bin")));
    }

    @Test
    void infersChineseNameFromEncodedUrl() throws Exception {
        String name = "中文 文件.txt";
        HttpResponse<String> response = postUrl(
                remoteBase + "/files/" + encodePath(name), null);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode data = json(response).path("data");
        assertEquals(name, data.path("file_name").asString());
        assertEquals("http://localhost:" + port + "/api/file/preview/" + name,
                data.path("preview_url").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/" + name)));
    }

    @Test
    void acceptsRawUnicodeUrl() throws Exception {
        String name = "原始中文.txt";
        HttpResponse<String> response = postUrl(
                remoteBase + "/files/" + name, null);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(name, json(response).path("data").path("file_name").asString());
    }

    @Test
    void followsRedirect() throws Exception {
        HttpResponse<String> response = postUrl(remoteBase + "/redirect", "redirect.txt");
        assertEquals(200, response.statusCode(), response.body());
        JsonNode data = json(response).path("data");
        assertEquals("redirect.txt", data.path("file_name").asString());
        JsonNode record = json(get("/api/file/info/redirect.txt")).path("data");
        assertEquals(md5("url redirect content".getBytes(StandardCharsets.UTF_8)),
                record.path("md5").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/redirect.txt")));
    }

    @Test
    void rejectsInvalidUrlsAndMissingName() throws Exception {
        assertError(postUrl("ftp://example.com/a.txt", null), 400, "OSS-300");
        assertError(postUrl("http://user:pass@127.0.0.1:" + remotePort()
                + "/files/a%20b.txt", null), 400, "OSS-300");
        assertError(postUrl("http:///files/a.txt", null), 400, "OSS-300");
        assertError(postUrl("", null), 400, "OSS-300");
        assertError(postUrl(remoteBase + "/", null), 400, "OSS-100");
    }

    @Test
    void explicitNameWithoutExtensionGetsUrlSuffix() throws Exception {
        HttpResponse<String> response = postUrl(remoteBase + "/files/plain.dat", "只改名");
        assertEquals(200, response.statusCode(), response.body());
        JsonNode data = json(response).path("data");
        assertEquals("只改名.dat", data.path("file_name").asString());
        assertEquals(".dat", data.path("extension").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/只改名.dat")));
    }

    @Test
    void explicitNameWithoutExtensionGetsSuffixFromContentWhenUrlHasNoSuffix() throws Exception {
        HttpResponse<String> response = postUrl(
                remoteBase + "/blob/3c4acf25fafc8b66e8230f40", "我的世界壁纸001");
        assertEquals(200, response.statusCode(), response.body());
        JsonNode data = json(response).path("data");
        assertEquals("我的世界壁纸001.jpg", data.path("file_name").asString());
        assertEquals(".jpg", data.path("extension").asString());
        assertEquals("image", data.path("file_type").asString());
        assertEquals("http://localhost:" + port + "/api/file/preview/我的世界壁纸001.jpg",
                data.path("preview_url").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/我的世界壁纸001.jpg")));

        JsonNode record = json(get("/api/file/info/我的世界壁纸001.jpg")).path("data");
        assertEquals("我的世界壁纸001.jpg", record.path("file_name").asString());
        assertEquals("image", record.path("file_type").asString());
    }

    @Test
    void explicitExtensionIsUsedWhenNameHasNoSuffix() throws Exception {
        HttpResponse<String> response = postUrl(
                remoteBase + "/files/ext-plain.dat", "我的世界壁纸002", ".WEBP");
        assertEquals(200, response.statusCode(), response.body());
        JsonNode data = json(response).path("data");
        assertEquals("我的世界壁纸002.webp", data.path("file_name").asString());
        assertEquals(".webp", data.path("extension").asString());
        assertEquals("image", data.path("file_type").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/我的世界壁纸002.webp")));

        JsonNode record = json(get("/api/file/info/我的世界壁纸002.webp")).path("data");
        assertEquals("我的世界壁纸002.webp", record.path("file_name").asString());
        assertEquals(md5("url ext plain content".getBytes(StandardCharsets.UTF_8)),
                record.path("md5").asString());
    }

    @Test
    void explicitExtensionWinsOverUrlSuffixAndContentSniffing() throws Exception {
        HttpResponse<String> response = postUrl(remoteBase + "/files/ext-priority.dat", "扩展名优先", "jpg");
        assertEquals(200, response.statusCode(), response.body());
        JsonNode data = json(response).path("data");
        assertEquals("扩展名优先.jpg", data.path("file_name").asString());
        assertEquals(".jpg", data.path("extension").asString());
        assertEquals("image", data.path("file_type").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/扩展名优先.jpg")));
    }

    @Test
    void explicitExtensionWithoutFileNameIsIgnored() throws Exception {
        HttpResponse<String> response = postUrl(remoteBase + "/files/ext-ignored.dat", null, "mp4");
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("ext-ignored.dat", json(response).path("data").path("file_name").asString());

        // file_name 为空时扩展名参数完全忽略，即便值不合法也不报错
        HttpResponse<String> ignored = postUrl(remoteBase + "/files/ext-ignored2.txt", "", "bad/ext");
        assertEquals(200, ignored.statusCode(), ignored.body());
        assertEquals("ext-ignored2.txt", json(ignored).path("data").path("file_name").asString());
    }

    @Test
    void explicitExtensionDoesNotOverrideSuffixAlreadyInFileName() throws Exception {
        HttpResponse<String> response = postUrl(remoteBase + "/files/ext-existing.dat", "已有后缀.txt", "jpg");
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("已有后缀.txt", json(response).path("data").path("file_name").asString());
    }

    @Test
    void invalidExplicitExtensionIsRejected() throws Exception {
        assertError(postUrl(remoteBase + "/files/ext-invalid.dat", "非法扩展名", "bad/ext"), 400, "OSS-001");
        assertError(postUrl(remoteBase + "/files/ext-invalid.dat", "非法扩展名2", "太长的扩展名超过十六个字符啊啊"), 400, "OSS-001");
        assertError(postUrl(remoteBase + "/files/ext-invalid.dat", "非法扩展名3", ".."), 400, "OSS-001");
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/非法扩展名.dat")));
    }

    @Test
    void downloadFailuresAndCompressedContentAreRejected() throws Exception {
        assertError(postUrl(remoteBase + "/fail", "failure.txt"), 502, "OSS-301");
        assertError(postUrl(remoteBase + "/gzip", "gzip.txt"), 502, "OSS-301");
        assertError(postUrl(remoteBase + "/missing", "missing.txt"), 502, "OSS-301");
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/failure.txt")));
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/gzip.txt")));
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/missing.txt")));
    }

    @Test
    void duplicateContentIsRejected() throws Exception {
        HttpResponse<String> first = postUrl(remoteBase + "/files/dup.txt", "url-first.txt");
        assertEquals(200, first.statusCode(), first.body());

        HttpResponse<String> second = postUrl(remoteBase + "/files/dup.txt", "url-second.txt");
        assertError(second, 409, "OSS-304");
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/url-second.txt")));
    }

    @Test
    void downloaderEnforcesSizeLimitAndCleansTempFile() throws Exception {
        long before = uploadTempCount();
        BizException error = assertThrows(BizException.class,
                () -> downloader.download(URI.create(remoteBase + "/files/a%20b.txt"), 5));
        assertEquals(ErrorCode.SIZE_LIMIT_EXCEEDED, error.code());
        assertEquals(before, uploadTempCount());
    }

    @Test
    void urlUploadRequiresAuthentication() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("url", remoteBase + "/files/a%20b.txt");
        HttpRequest request = HttpRequest.newBuilder(uri("/api/file/upload-url"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response = client.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertError(response, 401, "OSS-018");
    }

    @Test
    void bucketAndProjectInRequestBodyAreIgnored() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("url", remoteBase + "/files/scope.txt");
        body.put("file_name", "scope-current.txt");
        body.put("bucket", "other-bucket");
        body.put("project", "other-project");

        HttpResponse<String> response = postJson(body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode data = json(response).path("data");
        assertEquals("pet", data.path("bucket").asString());
        assertEquals("images", data.path("project").asString());
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/scope-current.txt")));
        assertFalse(Files.exists(ROOT.resolve("repository/other-bucket")));
    }

    private HttpResponse<String> postUrl(String url, String fileName) throws Exception {
        return postUrl(url, fileName, null);
    }

    private HttpResponse<String> postUrl(String url, String fileName, String extension) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("url", url);
        if (fileName != null) {
            body.put("file_name", fileName);
        }
        if (extension != null) {
            body.put("extension", extension);
        }
        return postJson(body);
    }

    private HttpResponse<String> postJson(Map<String, Object> body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri("/api/file/upload-url"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        mapper.writeValueAsString(body), StandardCharsets.UTF_8));
        TestAuth.apply(builder, client, mapper, port);
        return client.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path)).GET();
        TestAuth.apply(builder, client, mapper, port);
        return client.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private long uploadTempCount() throws IOException {
        Path temp = ROOT.resolve("temp");
        if (!Files.isDirectory(temp)) {
            return 0;
        }
        try (Stream<Path> stream = Files.list(temp)) {
            return stream.filter(path -> path.getFileName().toString().startsWith("upload-")).count();
        }
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private JsonNode json(HttpResponse<String> response) throws Exception {
        return mapper.readTree(response.body());
    }

    private static void assertError(HttpResponse<String> response, int status, String code) throws Exception {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(code, JsonMapper.builder().build().readTree(response.body())
                .path("error").path("code").asString(), response.body());
    }

    private static String encodePath(String name) throws Exception {
        return URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String md5(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-url-upload-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static int remotePort() {
        return REMOTE.getAddress().getPort();
    }

    private static HttpServer startRemote() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", UrlUploadApiTest::handle);
            server.start();
            remoteBase = "http://127.0.0.1:" + server.getAddress().getPort();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void handle(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (path.equals("/redirect")) {
            exchange.getResponseHeaders().add("Location", "/files/redirect.txt");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
            return;
        }
        if (path.equals("/fail")) {
            respond(exchange, 500, "remote failure".getBytes(StandardCharsets.UTF_8), null);
            return;
        }
        if (path.equals("/gzip")) {
            respond(exchange, 200, "compressed".getBytes(StandardCharsets.UTF_8), "gzip");
            return;
        }
        if (path.equals("/blob/3c4acf25fafc8b66e8230f40")) {
            respond(exchange, 200, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
                    0x00, 0x10, 'J', 'F', 'I', 'F', 0x00, 0x01, 0x01, 0x00,
                    0x00, 0x01, 0x00, 0x01, 0x00, 0x00}, null);
            return;
        }
        if (!path.startsWith("/files/")) {
            respond(exchange, 404, "not found".getBytes(StandardCharsets.UTF_8), null);
            return;
        }
        String name = path.substring("/files/".length());
        byte[] body = switch (name) {
            case "a b.txt" -> "url content a b".getBytes(StandardCharsets.UTF_8);
            case "custom.dat" -> "url custom content".getBytes(StandardCharsets.UTF_8);
            case "中文 文件.txt" -> "url chinese content".getBytes(StandardCharsets.UTF_8);
            case "原始中文.txt" -> "url raw unicode content".getBytes(StandardCharsets.UTF_8);
            case "redirect.txt" -> "url redirect content".getBytes(StandardCharsets.UTF_8);
            case "dup.txt" -> "url duplicate content".getBytes(StandardCharsets.UTF_8);
            case "scope.txt" -> "url scope content".getBytes(StandardCharsets.UTF_8);
            case "plain.dat" -> "url plain suffix content".getBytes(StandardCharsets.UTF_8);
            case "ext-plain.dat" -> "url ext plain content".getBytes(StandardCharsets.UTF_8);
            case "ext-priority.dat" -> "url ext priority content".getBytes(StandardCharsets.UTF_8);
            case "ext-ignored.dat" -> "url ext ignored content".getBytes(StandardCharsets.UTF_8);
            case "ext-ignored2.txt" -> "url ext ignored two content".getBytes(StandardCharsets.UTF_8);
            case "ext-existing.dat" -> "url ext existing content".getBytes(StandardCharsets.UTF_8);
            case "ext-invalid.dat" -> "url ext invalid content".getBytes(StandardCharsets.UTF_8);
            default -> null;
        };
        if (body == null) {
            respond(exchange, 404, "not found".getBytes(StandardCharsets.UTF_8), null);
            return;
        }
        respond(exchange, 200, body, null);
    }

    private static void respond(HttpExchange exchange, int status, byte[] body, String encoding)
            throws IOException {
        if (encoding != null) {
            exchange.getResponseHeaders().add("Content-Encoding", encoding);
        }
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
