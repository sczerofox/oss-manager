package org.lazy.oss.integration;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 运行中修改 max_upload_size：校验格式、立即约束普通上传和 URL 上传，并可恢复。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MaxUploadSizeApiTest {

    private static final Path ROOT = createRoot();
    private static final HttpServer REMOTE = startRemote();
    private static final byte[] EXACT_LOCAL = filled(2048, (byte) 0x41);
    private static final byte[] EXACT_REMOTE = filled(2048, (byte) 0x42);
    private static final byte[] TOO_BIG_LOCAL = filled(2049, (byte) 0x43);
    private static final byte[] TOO_BIG_REMOTE = filled(2049, (byte) 0x44);
    private static String remoteBase;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @AfterAll
    static void stopRemote() {
        REMOTE.stop(0);
    }

    @Test
    void runtimeMaxUploadSizeAppliesImmediately() throws Exception {
        String token = TestAuth.token(client, mapper, port);

        HttpResponse<String> missingToken = send("PUT", "/api/config/max-upload-size",
                "{\"max_upload_size\":\"2KB\"}", null);
        assertError(missingToken, 401, "OSS-018");

        assertEquals(52_428_800L, configMax(token));

        HttpResponse<String> updated = send("PUT", "/api/config/max-upload-size",
                "{\"max_upload_size\":\"2KB\"}", token);
        assertEquals(200, updated.statusCode(), updated.body());
        assertEquals(2048L, json(updated).path("data").path("max_upload_size").asLong());
        assertEquals(2048L, storedMax());

        assertError(upload("too-big-local.bin", TOO_BIG_LOCAL, token), 413, "OSS-303");
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/too-big-local.bin")));
        assertEquals(200, upload("exact-local.bin", EXACT_LOCAL, token).statusCode());

        assertError(postUrl(remoteBase + "/too-big.bin", "too-big-url.bin", token), 413, "OSS-303");
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/too-big-url.bin")));
        assertEquals(200, postUrl(remoteBase + "/exact.bin", "exact-url.bin", token).statusCode());

        HttpResponse<String> numeric = send("PUT", "/api/config/max-upload-size",
                "{\"max_upload_size\":10485760}", token);
        assertEquals(200, numeric.statusCode(), numeric.body());
        assertEquals(10_485_760L, json(numeric).path("data").path("max_upload_size").asLong());

        String[] invalid = {
                "{\"max_upload_size\":\"1023\"}",
                "{\"max_upload_size\":\"101GB\"}",
                "{\"max_upload_size\":\"1.5MB\"}",
                "{\"max_upload_size\":\"abc\"}",
                "{\"max_upload_size\":-1}",
                "{\"max_upload_size\":true}",
                "{\"max_upload_size\":null}",
                "{}"
        };
        long before = storedMax();
        for (String body : invalid) {
            HttpResponse<String> response = send("PUT", "/api/config/max-upload-size", body, token);
            assertError(response, 400, "OSS-001");
            assertEquals(before, storedMax(), body);
        }

        HttpResponse<String> restored = send("PUT", "/api/config/max-upload-size",
                "{\"max_upload_size\":52428800}", token);
        assertEquals(200, restored.statusCode(), restored.body());
        assertEquals(52_428_800L, storedMax());
    }

    private long configMax(String token) throws Exception {
        HttpResponse<String> response = send("GET", "/api/config", null, token);
        assertEquals(200, response.statusCode(), response.body());
        return json(response).path("data").path("max_upload_size").asLong();
    }

    private long storedMax() throws Exception {
        JsonNode stored = mapper.readTree(Files.readString(
                ROOT.resolve("config/config.json"), StandardCharsets.UTF_8));
        return stored.path("max_upload_size").asLong();
    }

    private HttpResponse<String> upload(String fileName, byte[] bytes, String token) throws Exception {
        String boundary = "----oss-size-test-" + System.nanoTime();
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

    private HttpResponse<String> postUrl(String url, String fileName, String token) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("url", url);
        payload.put("file_name", fileName);
        HttpRequest request = HttpRequest.newBuilder(uri("/api/file/upload-url"))
                .header("Content-Type", "application/json")
                .header("X-OSS-Token", token)
                .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload),
                        StandardCharsets.UTF_8))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> send(String method, String path, String body, String token)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json");
        if (token != null) {
            builder.header("X-OSS-Token", token);
        }
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body,
                    StandardCharsets.UTF_8));
        }
        return client.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private void assertError(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(code, json(response).path("error").path("code").asString(), response.body());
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

    private static byte[] filled(int size, byte value) {
        byte[] bytes = new byte[size];
        Arrays.fill(bytes, value);
        return bytes;
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-max-upload-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static HttpServer startRemote() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/exact.bin", exchange -> respond(exchange, EXACT_REMOTE));
            server.createContext("/too-big.bin", exchange -> respond(exchange, TOO_BIG_REMOTE));
            server.start();
            remoteBase = "http://127.0.0.1:" + server.getAddress().getPort();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void respond(HttpExchange exchange, byte[] bytes) throws IOException {
        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
