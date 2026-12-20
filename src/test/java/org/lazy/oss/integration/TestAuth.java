package org.lazy.oss.integration;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 集成测试共用：首次使用时创建唯一账号与 pet/images 上下文，并缓存 token。 */
final class TestAuth {

    private static final Map<Integer, String> TOKENS = new ConcurrentHashMap<>();

    private TestAuth() {
    }

    static String token(HttpClient client, JsonMapper mapper, int port) throws Exception {
        String existing = TOKENS.get(port);
        if (existing != null) {
            return existing;
        }
        synchronized (TestAuth.class) {
            existing = TOKENS.get(port);
            if (existing != null) {
                return existing;
            }
            String token = login(client, mapper, port);
            if (token == null) {
                HttpResponse<String> created = post(client, mapper, port, "/api/user/create",
                        Map.of("username", "lazy", "password", "123456"), null);
                if (created.statusCode() != 200) {
                    throw new IllegalStateException("创建测试账号失败："
                            + created.statusCode() + " " + created.body());
                }
                token = login(client, mapper, port);
            }
            if (token == null) {
                throw new IllegalStateException("测试账号登录失败");
            }
            ensureContext(client, mapper, port, token);
            TOKENS.put(port, token);
            return token;
        }
    }

    static void apply(HttpRequest.Builder builder, HttpClient client, JsonMapper mapper, int port)
            throws Exception {
        builder.header("X-OSS-Token", token(client, mapper, port));
    }

    private static void ensureContext(HttpClient client, JsonMapper mapper, int port, String token)
            throws Exception {
        HttpResponse<String> bucket = post(client, mapper, port, "/api/bucket/add",
                Map.of("name", "pet"), token);
        requireOkOrExisting(bucket, "OSS-201", "创建测试 Bucket 失败");
        HttpResponse<String> useBucket =
                post(client, mapper, port, "/api/bucket/use/pet", Map.of(), token);
        requireOk(useBucket, "切换测试 Bucket 失败");

        HttpResponse<String> project = post(client, mapper, port, "/api/project/add",
                Map.of("name", "images"), token);
        requireOkOrExisting(project, "OSS-206", "创建测试 Project 失败");
        HttpResponse<String> useProject =
                post(client, mapper, port, "/api/project/use/images", Map.of(), token);
        requireOk(useProject, "切换测试 Project 失败");
    }

    private static String login(HttpClient client, JsonMapper mapper, int port) throws Exception {
        HttpResponse<String> response = post(client, mapper, port, "/api/user/login",
                Map.of("username", "lazy", "password", "123456"), null);
        if (response.statusCode() != 200) {
            return null;
        }
        JsonNode data = mapper.readTree(response.body()).path("data");
        String token = data.path("token").asText();
        return token.isBlank() ? null : token;
    }

    private static void requireOkOrExisting(HttpResponse<String> response, String existsCode,
                                            String message) {
        if (response.statusCode() == 200) {
            return;
        }
        if (response.statusCode() == 409) {
            return;
        }
        throw new IllegalStateException(message + "：" + response.statusCode() + " " + response.body());
    }

    private static void requireOk(HttpResponse<String> response, String message) {
        if (response.statusCode() != 200) {
            throw new IllegalStateException(message + "：" + response.statusCode() + " " + response.body());
        }
    }

    private static HttpResponse<String> post(HttpClient client, JsonMapper mapper, int port,
                                             String path, Map<String, ?> body, String token)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(
                        mapper.writeValueAsString(body), StandardCharsets.UTF_8));
        if (token != null) {
            builder.header("X-OSS-Token", token);
        }
        return client.send(builder.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
}
