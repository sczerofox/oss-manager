package org.lazy.oss.sdk;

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
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 普通上传的 project 参数：只发送 project（支持指定项目），绝不发送 bucket。 */
class OssUploadProjectTest {

    @TempDir
    Path tempDir;

    private HttpServer server;
    private final List<String> queries = new ArrayList<>();
    private OssClient client;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/file/upload", this::handleUpload);
        server.start();
        client = new OssClient(OssClientConfig.builder()
                .http()
                .baseUrl("http://127.0.0.1:" + server.getAddress().getPort())
                .token("test-token")
                .autoLogin(false)
                .autoContext(false)
                .build());
    }

    @AfterEach
    void stopServer() {
        if (client != null) {
            client.close();
        }
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void uploadWithProjectSendsProjectAndNeverBucket() throws Exception {
        Path file = tempDir.resolve("local.txt");
        Files.writeString(file, "local content", StandardCharsets.UTF_8);

        FileInfo fromPath = client.upload(file, "remote.txt", "archive").orThrow();
        assertEquals("archive", fromPath.project());
        assertEquals("pet", fromPath.bucket());
        assertTrue(queries.get(0).contains("project=archive"), queries.get(0));
        assertTrue(queries.get(0).contains("name=remote.txt"), queries.get(0));
        assertFalse(queries.get(0).contains("bucket="), queries.get(0));

        FileInfo fromBytes = client.uploadToProject("note.txt",
                "bytes content".getBytes(StandardCharsets.UTF_8), "archive").orThrow();
        assertEquals("archive", fromBytes.project());
        assertTrue(queries.get(1).contains("project=archive"), queries.get(1));
        assertFalse(queries.get(1).contains("bucket="), queries.get(1));

        // 不指定 project 时不发送 project / bucket，由服务端沿用当前项目与当前桶
        client.upload(file).orThrow();
        assertFalse(queries.get(2).contains("project="), queries.get(2));
        assertFalse(queries.get(2).contains("bucket="), queries.get(2));
    }

    private void handleUpload(HttpExchange exchange) throws IOException {
        queries.add(exchange.getRequestURI().getRawQuery() == null
                ? "" : exchange.getRequestURI().getRawQuery());
        byte[] body = exchange.getRequestBody().readAllBytes();
        exchange.getRequestBody().close();
        String name = queries.get(queries.size() - 1).contains("name=remote.txt")
                ? "remote.txt" : "uploaded.txt";
        String json = "{\"ok\":true,\"data\":{\"file_id\":\"oss-file-20261224-1\","
                + "\"file_name\":\"" + name + "\",\"bucket\":\"pet\",\"project\":\"archive\","
                + "\"size\":" + body.length + ",\"md5\":\"0123456789abcdef0123456789abcdef\","
                + "\"extension\":\".txt\",\"file_type\":\"text\","
                + "\"preview_url\":\"http://localhost:4122/api/file/preview/" + name + "\","
                + "\"download_url\":\"http://localhost:4122/api/file/download/" + name + "\"}}";
        byte[] response = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(response);
        }
    }
}
