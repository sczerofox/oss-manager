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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SDK 链接一致性：GET 检查与口令确认后 POST 批量修正前缀。 */
class OssLinkConsistencyTest {

    private HttpServer server;
    private final AtomicReference<String> body = new AtomicReference<>("");
    private final AtomicReference<String> tokenHeader = new AtomicReference<>();
    private final AtomicInteger requests = new AtomicInteger();
    private OssClient client;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/system/link-consistency", this::handle);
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
    void checkAndRepairParseResponses() {
        LinkConsistencyReportInfo report = client.linkConsistency().orThrow();
        assertEquals("test-token", tokenHeader.get());
        assertFalse(report.consistent());
        assertEquals(1, report.mismatchCount());
        assertEquals("http://192.168.31.50:4122", report.links().get(0).storedPrefix());

        LinkConsistencyRepairInfo repaired = client.repairLinkConsistency("123456").orThrow();
        assertTrue(body.get().contains("\"password\":\"123456\""), body.get());
        assertEquals(1, repaired.updatedCount());
        assertEquals("http://localhost:4122", repaired.baseUrl());
        assertTrue(repaired.report().consistent());
    }

    @Test
    void emptyPasswordIsRejectedLocallyWithoutRequest() {
        int before = requests.get();
        OssResult<LinkConsistencyRepairInfo> result = client.repairLinkConsistency("");
        assertTrue(result.isFailure());
        assertEquals("OSS-001", result.error().code());
        assertEquals(before, requests.get(), "空口令不应发请求");
    }

    private void handle(HttpExchange exchange) throws IOException {
        requests.incrementAndGet();
        tokenHeader.set(exchange.getRequestHeaders().getFirst("X-OSS-Token"));
        String path = exchange.getRequestURI().getPath();
        String response;
        if (path.endsWith("/repair")) {
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            response = "{\"ok\":true,\"data\":{\"updated_count\":1,\"base_url\":\"http://localhost:4122\","
                    + "\"message\":\"已修正 1 条链接前缀\",\"report\":{\"checked_at\":\"2026-12-25T00:00:00\","
                    + "\"consistent\":true,\"host\":\"localhost\",\"port\":4122,"
                    + "\"base_url\":\"http://localhost:4122\",\"total_links\":1,\"mismatch_count\":0,"
                    + "\"links\":[]}}}";
        } else {
            response = "{\"ok\":true,\"data\":{\"checked_at\":\"2026-12-25T00:00:00\",\"consistent\":false,"
                    + "\"host\":\"localhost\",\"port\":4122,\"base_url\":\"http://localhost:4122\","
                    + "\"total_links\":1,\"mismatch_count\":1,\"links\":[{\"type\":\"avatar\","
                    + "\"location\":\"user_account.avatar\",\"description\":\"用户头像\","
                    + "\"stored_url\":\"http://192.168.31.50:4122/api/temp/preview/user_avatar.jpg\","
                    + "\"stored_prefix\":\"http://192.168.31.50:4122\","
                    + "\"expected_url\":\"http://localhost:4122/api/temp/preview/user_avatar.jpg\","
                    + "\"consistent\":false}]}}";
        }
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
