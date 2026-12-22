package org.lazy.oss.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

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

/** 监听配置接口：鉴权、部分更新、校验、落盘与重启标记。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ServerConfigApiTest {

    private static final Path ROOT = createRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-server-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void serverConfigIsProtectedValidatedAndRequiresRestart() throws Exception {
        HttpResponse<String> missingToken = send("GET", "/api/config/server", null, null);
        assertEquals(401, missingToken.statusCode(), missingToken.body());
        assertEquals("OSS-018", json(missingToken).path("error").path("code").asString());

        String token = TestAuth.token(client, mapper, port);
        JsonNode initial = json(send("GET", "/api/config/server", null, token)).path("data");
        assertTrue(initial.path("enabled").asBoolean());
        assertEquals("localhost", initial.path("host").asString());
        assertEquals(4122, initial.path("port").asInt());
        assertEquals("0.0.0.0", initial.path("ip_address").asString());
        assertEquals("", initial.path("base_url").asString());
        assertFalse(initial.path("restart_required").asBoolean());

        HttpResponse<String> updated = send("PUT", "/api/config/server",
                "{\"host\":\"127.0.0.1\",\"port\":4222,"
                        + "\"ip_address\":\"172.20.10.10\","
                        + "\"base_url\":\"http://172.20.10.10:4222/\"}", token);
        assertEquals(200, updated.statusCode(), updated.body());
        JsonNode data = json(updated).path("data");
        assertTrue(data.path("enabled").asBoolean());
        assertEquals("127.0.0.1", data.path("host").asString());
        assertEquals(4222, data.path("port").asInt());
        assertEquals("172.20.10.10", data.path("ip_address").asString());
        assertEquals("http://172.20.10.10:4222", data.path("base_url").asString());
        assertTrue(data.path("restart_required").asBoolean());

        JsonNode stored = mapper.readTree(Files.readString(ROOT.resolve("config/server.json"),
                StandardCharsets.UTF_8));
        assertEquals("127.0.0.1", stored.path("host").asString());
        assertEquals(4222, stored.path("port").asInt());
        assertEquals("172.20.10.10", stored.path("ip_address").asString());
        assertEquals("http://172.20.10.10:4222", stored.path("base_url").asString());

        JsonNode status = json(send("GET", "/api/system/status", null, token)).path("data");
        assertEquals("localhost", status.path("host").asString());
        assertEquals(port, status.path("port").asInt());
        assertTrue(json(send("GET", "/api/config/server", null, token))
                .path("data").path("restart_required").asBoolean());

        HttpResponse<String> badHost = send("PUT", "/api/config/server",
                "{\"host\":\"http://bad\"}", token);
        assertEquals(400, badHost.statusCode(), badHost.body());
        assertEquals("OSS-001", json(badHost).path("error").path("code").asString());

        HttpResponse<String> badPort = send("PUT", "/api/config/server",
                "{\"port\":70000}", token);
        assertEquals(400, badPort.statusCode(), badPort.body());
        assertEquals("OSS-001", json(badPort).path("error").path("code").asString());

        HttpResponse<String> badBaseUrl = send("PUT", "/api/config/server",
                "{\"base_url\":\"ftp://bad\"}", token);
        assertEquals(400, badBaseUrl.statusCode(), badBaseUrl.body());
        assertEquals("OSS-001", json(badBaseUrl).path("error").path("code").asString());
        assertEquals("http://172.20.10.10:4222", mapper.readTree(Files.readString(
                ROOT.resolve("config/server.json"), StandardCharsets.UTF_8)).path("base_url").asString(),
                "失败的 base_url 更新不能写盘");

        HttpResponse<String> badIpAddress = send("PUT", "/api/config/server",
                "{\"ip_address\":\"http://bad\"}", token);
        assertEquals(400, badIpAddress.statusCode(), badIpAddress.body());
        assertEquals("OSS-001", json(badIpAddress).path("error").path("code").asString());
        assertEquals("172.20.10.10", mapper.readTree(Files.readString(
                ROOT.resolve("config/server.json"), StandardCharsets.UTF_8)).path("ip_address").asString(),
                "失败的 ip_address 更新不能写盘");

        JsonNode ipv6 = json(send("PUT", "/api/config/server",
                "{\"ip_address\":\"[::1]\"}", token)).path("data");
        assertEquals("::1", ipv6.path("ip_address").asString());

        JsonNode cleared = json(send("PUT", "/api/config/server",
                "{\"ip_address\":\"172.20.10.10\"}", token)).path("data");
        assertEquals("172.20.10.10", cleared.path("ip_address").asString());

        JsonNode bare = json(send("PUT", "/api/config/server",
                "{\"base_url\":\"172.20.10.10\"}", token)).path("data");
        assertEquals("http://172.20.10.10:4222", bare.path("base_url").asString());
        assertEquals("172.20.10.10", bare.path("ip_address").asString());

        HttpResponse<String> empty = send("PUT", "/api/config/server", "{}", token);
        assertEquals(400, empty.statusCode(), empty.body());
        assertEquals("OSS-001", json(empty).path("error").path("code").asString());

        JsonNode disabled = json(send("PUT", "/api/config/server",
                "{\"enabled\":false}", token)).path("data");
        assertFalse(disabled.path("enabled").asBoolean());
        assertEquals("127.0.0.1", disabled.path("host").asString());
        assertEquals(4222, disabled.path("port").asInt());
        assertEquals("172.20.10.10", disabled.path("ip_address").asString());
        assertEquals("http://172.20.10.10:4222", disabled.path("base_url").asString());
        assertTrue(disabled.path("restart_required").asBoolean());
        assertFalse(mapper.readTree(Files.readString(ROOT.resolve("config/server.json"),
                StandardCharsets.UTF_8)).path("enabled").asBoolean());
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
            builder.PUT(HttpRequest.BodyPublishers.ofString(body == null ? "" : body,
                    StandardCharsets.UTF_8));
        }
        return client.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private JsonNode json(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }
}
