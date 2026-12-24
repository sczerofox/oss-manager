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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SDK 口令校验：POST /api/user/verify-password，携带口令与 token，解析结果。 */
class OssVerifyPasswordTest {

    private HttpServer server;
    private final AtomicReference<String> body = new AtomicReference<>();
    private final AtomicReference<String> tokenHeader = new AtomicReference<>();
    private OssClient client;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/user/verify-password", this::handle);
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
    void verifyPasswordSendsPasswordAndParsesResult() {
        PasswordVerifyInfo info = client.verifyPassword("123456").orThrow();

        assertEquals("test-token", tokenHeader.get());
        assertTrue(body.get().contains("\"password\":\"123456\""), body.get());
        assertTrue(info.valid());
        assertEquals("口令验证通过", info.message());
    }

    @Test
    void emptyPasswordIsRejectedLocallyWithoutRequest() {
        OssResult<PasswordVerifyInfo> result = client.verifyPassword("");
        assertTrue(result.isFailure());
        assertEquals("OSS-001", result.error().code());
        assertNull(body.get(), "空口令不应发请求");
    }

    private void handle(HttpExchange exchange) throws IOException {
        body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
        tokenHeader.set(exchange.getRequestHeaders().getFirst("X-OSS-Token"));
        byte[] response = "{\"ok\":true,\"data\":{\"valid\":true,\"message\":\"口令验证通过\"}}"
                .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, response.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(response);
        }
    }
}
