package org.lazy.oss.integration;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 文件列表的搜索、排序、分页联动与批量删除。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FileListApiTest {

    private static final Path ROOT = createRoot();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();
    private String alphaFileId;

    @Test
    @Order(1)
    void defaultSortIsNameAndEchoesSort() throws Exception {
        upload("b.txt", "bbbb");
        upload("A.txt", "aa");
        upload("c.txt", "ccc");

        JsonNode data = json(get("/api/file/list?page=1&size=10")).path("data");
        assertEquals(3, data.path("total").asInt());
        assertEquals("name", data.path("sort").asString());
        assertTrue(data.path("search").isMissingNode() || data.path("search").isNull());
        assertEquals(List.of("A.txt", "b.txt", "c.txt"),
                names(data.path("records")));
    }

    @Test
    @Order(2)
    void sizeSortPutsLargestFirst() throws Exception {
        JsonNode data = json(get("/api/file/list?page=1&size=10&sort=size")).path("data");
        assertEquals("size", data.path("sort").asString());
        assertEquals(List.of("b.txt", "c.txt", "A.txt"),
                names(data.path("records")));
    }

    @Test
    @Order(3)
    void searchMatchesNameAndFileIdIgnoringAsciiCase() throws Exception {
        upload("Alpha 1.txt", "alpha-one");
        upload("beta.txt", "beta-two");

        JsonNode byName = json(get("/api/file/list?search=ALPHA")).path("data");
        assertEquals(1, byName.path("total").asInt());
        assertEquals("ALPHA", byName.path("search").asString());
        assertEquals(List.of("Alpha 1.txt"), names(byName.path("records")));
        alphaFileId = byName.path("records").get(0).path("file_id").asString();
        assertTrue(alphaFileId.matches("oss-file-\\d{8}-\\d+"));

        JsonNode byId = json(get("/api/file/list?search="
                + alphaFileId.toUpperCase(Locale.ROOT))).path("data");
        assertEquals(1, byId.path("total").asInt());
        assertEquals(List.of("Alpha 1.txt"), names(byId.path("records")));

        JsonNode byPrefix = json(get("/api/file/list?search=OSS-FILE-&sort=id")).path("data");
        assertEquals(5, byPrefix.path("total").asInt());
        assertEquals("id", byPrefix.path("sort").asString());
    }

    @Test
    @Order(4)
    void filterThenSortThenPaginateIsStable() throws Exception {
        for (int i = 1; i <= 5; i++) {
            upload("doc" + i + ".txt", String.valueOf(i).repeat(i));
        }

        JsonNode page1 = json(get("/api/file/list?search=doc&sort=size&page=1&size=2")).path("data");
        assertEquals(5, page1.path("total").asInt());
        assertEquals(3, page1.path("total_pages").asInt());
        assertEquals("doc", page1.path("search").asString());
        assertEquals("size", page1.path("sort").asString());
        assertEquals(List.of("doc5.txt", "doc4.txt"), names(page1.path("records")));

        JsonNode page2 = json(get("/api/file/list?search=doc&sort=size&page=2&size=2")).path("data");
        assertEquals(List.of("doc3.txt", "doc2.txt"), names(page2.path("records")));

        JsonNode page3 = json(get("/api/file/list?search=doc&sort=size&page=3&size=2")).path("data");
        assertEquals(List.of("doc1.txt"), names(page3.path("records")));

        JsonNode page4 = json(get("/api/file/list?search=doc&sort=size&page=4&size=2")).path("data");
        assertEquals(0, page4.path("records").size());
        assertEquals(5, page4.path("total").asInt());
    }

    @Test
    @Order(5)
    void invalidSortAndPagingAreRejected() throws Exception {
        assertError(get("/api/file/list?sort=date"), 400, "OSS-001");
        assertError(get("/api/file/list?sort=NAME"), 400, "OSS-001");
        assertError(get("/api/file/list?page=0"), 400, "OSS-001");
        assertError(get("/api/file/list?size=1001"), 400, "OSS-001");
    }

    @Test
    @Order(6)
    void batchDeleteReturnsPartialResultAndValidationErrors() throws Exception {
        String del1 = fileId(upload("del1.txt", "del-one"));
        String del2 = fileId(upload("del2.txt", "del-two"));
        upload("keep.txt", "keep-three");

        HttpResponse<String> partial = postJson("/api/file/delete-batch",
                mapper.writeValueAsString(Map.of(
                        "identifiers", List.of(del1, "missing.txt", "del2.txt"))));
        assertEquals(200, partial.statusCode(), partial.body());
        JsonNode data = json(partial).path("data");
        assertEquals(3, data.path("total").asInt());
        assertEquals(2, data.path("deleted_count").asInt());
        assertEquals(1, data.path("failed_count").asInt());
        assertEquals(2, data.path("deleted").size());
        assertEquals(1, data.path("failed").size());
        assertEquals("missing.txt", data.path("failed").get(0).path("identifier").asString());
        assertEquals("OSS-002", data.path("failed").get(0).path("code").asString());
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/del1.txt")));
        assertFalse(Files.exists(ROOT.resolve("repository/pet/images/del2.txt")));
        assertTrue(Files.isRegularFile(ROOT.resolve("repository/pet/images/keep.txt")));

        assertEquals(0, json(get("/api/file/list?search=del")).path("data").path("total").asInt());
        assertEquals(1, json(get("/api/file/list?search=keep")).path("data").path("total").asInt());

        assertError(postJson("/api/file/delete-batch",
                mapper.writeValueAsString(Map.of("identifiers", List.of()))), 400, "OSS-001");
        assertError(postJson("/api/file/delete-batch",
                mapper.writeValueAsString(Map.of(
                        "identifiers", List.of("keep.txt", "KEEP.TXT")))), 400, "OSS-001");
        assertEquals(1, json(get("/api/file/list?search=keep")).path("data").path("total").asInt());

        List<String> tooMany = new ArrayList<>();
        for (int i = 0; i < 101; i++) {
            tooMany.add("x" + i + ".txt");
        }
        assertError(postJson("/api/file/delete-batch",
                mapper.writeValueAsString(Map.of("identifiers", tooMany))), 400, "OSS-001");
    }

    @Test
    @Order(7)
    void idSortUsesNumericDailySequence() throws Exception {
        for (int i = 0; i < 12; i++) {
            upload("num" + String.format("%02d", i) + ".txt", "num-content-" + i);
        }
        JsonNode data = json(get("/api/file/list?search=num&sort=id&size=20")).path("data");
        assertEquals(12, data.path("total").asInt());
        assertEquals("id", data.path("sort").asString());
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            expected.add("num" + String.format("%02d", i) + ".txt");
        }
        assertEquals(expected, names(data.path("records")));
    }

    private HttpResponse<String> upload(String fileName, String content) throws Exception {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        String boundary = "----oss" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        write(body, "--" + boundary + "\r\n");
        write(body, "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n");
        write(body, "Content-Type: application/octet-stream\r\n\r\n");
        body.write(bytes);
        write(body, "\r\n--" + boundary + "--\r\n");

        HttpRequest.Builder builder = HttpRequest.newBuilder(uri("/api/file/upload"))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary);
        TestAuth.apply(builder, client, mapper, port);
        HttpRequest request = builder.POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        HttpResponse<String> response = client.send(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        assertEquals(200, response.statusCode(), response.body());
        return response;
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

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private JsonNode json(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }

    private String fileId(HttpResponse<String> uploadResponse) {
        return json(uploadResponse).path("data").path("file_id").asString();
    }

    private List<String> names(JsonNode records) {
        List<String> names = new ArrayList<>();
        for (JsonNode record : records) {
            names.add(record.path("file_name").asString());
        }
        return names;
    }

    private void assertError(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(code, json(response).path("error").path("code").asString());
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-file-list-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
