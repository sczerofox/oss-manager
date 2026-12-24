package org.lazy.oss.sdk;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SDK 扫描导入：POST /api/file/scan 携带口令，解析计数与跳过列表。 */
class OssScanFilesTest {

    private HttpServer server;
    private final AtomicReference<String> body = new AtomicReference<>();
    private final AtomicReference<String> tokenHeader = new AtomicReference<>();
    private OssClient client;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/file/scan", this::handle);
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
    void scanFilesSendsPasswordAndParsesResult() {
        FileScanInfo info = client.scanFiles("123456").orThrow();

        assertEquals("test-token", tokenHeader.get());
        assertTrue(body.get().contains("\"password\":\"123456\""), body.get());
        assertEquals("pet", info.bucket());
        assertEquals("images", info.project());
        assertEquals(5, info.scanned());
        assertEquals(2, info.imported());
        assertEquals(3, info.skipped());
        assertEquals(2, info.skippedItems().size());
        assertEquals("indexed.txt", info.skippedItems().get(0).fileName());
        assertTrue(info.skippedItems().get(0).reason().contains("已有同名文件记录"));
    }

    @Test
    void emptyPasswordIsRejectedLocallyWithoutRequest() {
        OssResult<FileScanInfo> result = client.scanFiles("");
        assertTrue(result.isFailure());
        assertEquals("OSS-001", result.error().code());
        assertEquals(null, body.get(), "空口令不应发请求");
    }

    private void handle(HttpExchange exchange) throws IOException {
        body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        tokenHeader.set(exchange.getRequestHeaders().getFirst("X-OSS-Token"));
        String json = "{\"ok\":true,\"data\":{\"bucket\":\"pet\",\"project\":\"images\","
                + "\"scanned\":5,\"imported\":2,\"skipped\":3,"
                + "\"skipped_items\":[{\"file_name\":\"indexed.txt\",\"reason\":\"已有同名文件记录，跳过\"},"
                + "{\"file_name\":\"subdir\",\"reason\":\"不是普通文件\"}]}}";
        byte[] response = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(response);
        }
    }
}
