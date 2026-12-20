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

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 数据一致性：只读发现四类文件异常，并且不删除、不覆盖、不重建元数据。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ConsistencyApiTest {

    private static final Path ROOT = createRoot();
    private static final Path IMAGES = ROOT.resolve("repository/pet/images");
    private static String cleanId;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("oss.root", ROOT::toString);
    }

    private static Path createRoot() {
        try {
            return Files.createTempDirectory("oss-consistency-api-");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Value("${local.server.port}")
    private int port;

    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    @Order(1)
    void baselineIsConsistent() throws Exception {
        HttpResponse<String> uploaded = upload("clean.txt", "clean-content".getBytes(StandardCharsets.UTF_8));
        assertEquals(200, uploaded.statusCode(), uploaded.body());
        cleanId = data(uploaded).path("file_id").asString();

        JsonNode report = consistency();
        assertTrue(report.path("consistent").asBoolean(), report.toString());
        assertEquals(0, report.path("issue_count").asInt(), report.toString());
        assertEquals(0, report.path("issues").size(), report.toString());
        assertTrue(report.path("checked_normal_files").asInt() >= 1, report.toString());
        assertTrue(report.path("checked_repository_files").asInt() >= 1, report.toString());
    }

    @Test
    @Order(2)
    void detectsFourAnomaliesWithoutRepairingThem() throws Exception {
        String missingBody = "missing-content";
        String sizeBody = "size-original";
        String md5Body = "md5-original";
        String changedSizeBody = "size-original-plus";
        String changedMd5Body = "md5-originam";

        String missingId = uploadId("missing.txt", missingBody);
        String sizeId = uploadId("size.txt", sizeBody);
        String md5Id = uploadId("md5.txt", md5Body);

        Path missingPath = IMAGES.resolve("missing.txt");
        Path sizePath = IMAGES.resolve("size.txt");
        Path md5Path = IMAGES.resolve("md5.txt");
        Path orphanPath = IMAGES.resolve("orphan.txt");
        Files.delete(missingPath);
        Files.writeString(sizePath, changedSizeBody, StandardCharsets.UTF_8);
        Files.writeString(md5Path, changedMd5Body, StandardCharsets.UTF_8);
        Files.writeString(orphanPath, "orphan-content", StandardCharsets.UTF_8);

        JsonNode report = consistency();
        assertFalse(report.path("consistent").asBoolean(), report.toString());
        assertTrue(report.path("issue_count").asInt() >= 4, report.toString());

        JsonNode missing = issue(report, "metadata_file_missing", "file_id", missingId);
        assertNotNull(missing, report.toString());
        assertEquals("missing.txt", missing.path("file_name").asString());

        JsonNode orphan = issue(report, "file_metadata_missing", "file_name", "orphan.txt");
        assertNotNull(orphan, report.toString());
        assertEquals("orphan.txt", orphan.path("file_name").asString());

        JsonNode sizeIssue = issue(report, "file_size_mismatch", "file_id", sizeId);
        assertNotNull(sizeIssue, report.toString());
        assertEquals((long) sizeBody.length(), sizeIssue.path("expected_size").asLong());
        assertEquals((long) changedSizeBody.length(), sizeIssue.path("actual_size").asLong());

        JsonNode md5Issue = issue(report, "file_md5_mismatch", "file_id", md5Id);
        assertNotNull(md5Issue, report.toString());
        assertTrue(md5Issue.path("expected_md5").asString().matches("[0-9a-f]{32}"));
        assertTrue(md5Issue.path("actual_md5").asString().matches("[0-9a-f]{32}"));
        assertFalse(md5Issue.path("expected_md5").asString()
                .equals(md5Issue.path("actual_md5").asString()));

        // 只检查：磁盘上的缺失、损坏和孤儿文件都不能被自动修复或删除
        assertFalse(Files.exists(missingPath));
        assertEquals(changedSizeBody, Files.readString(sizePath, StandardCharsets.UTF_8));
        assertEquals(changedMd5Body, Files.readString(md5Path, StandardCharsets.UTF_8));
        assertEquals("orphan-content", Files.readString(orphanPath, StandardCharsets.UTF_8));

        // 元数据也不能被自动删除或改写
        JsonNode missingInfo = data(get("/api/file/info/missing.txt"));
        assertEquals(missingId, missingInfo.path("file_id").asString());
        assertEquals(missingBody.length(), missingInfo.path("size").asInt());
        JsonNode sizeInfo = data(get("/api/file/info/size.txt"));
        assertEquals(sizeBody.length(), sizeInfo.path("size").asInt());
        JsonNode md5Info = data(get("/api/file/info/md5.txt"));
        assertEquals(md5Body.length(), md5Info.path("size").asInt());
        assertEquals(404, get("/api/file/info/orphan.txt").statusCode());

        // 手动恢复现场后应重新一致
        Files.writeString(missingPath, missingBody, StandardCharsets.UTF_8);
        Files.writeString(sizePath, sizeBody, StandardCharsets.UTF_8);
        Files.writeString(md5Path, md5Body, StandardCharsets.UTF_8);
        Files.delete(orphanPath);

        JsonNode clean = consistency();
        assertTrue(clean.path("consistent").asBoolean(), clean.toString());
        assertEquals(0, clean.path("issue_count").asInt(), clean.toString());
    }

    @Test
    @Order(3)
    void checksTrashAndShareSnapshots() throws Exception {
        String deletedId = uploadId("trashed.txt", "trashed-content");
        assertEquals(200, send("DELETE", "/api/file/delete/trashed.txt", null).statusCode());
        Path trashFile = ROOT.resolve("trash/.files/pet/images/" + deletedId + "/trashed.txt");
        assertTrue(Files.isRegularFile(trashFile));
        byte[] trashedBytes = Files.readAllBytes(trashFile);

        Files.delete(trashFile);
        JsonNode missingTrash = consistency();
        assertNotNull(issue(missingTrash, "trash_entry_data_missing", "file_id", deletedId),
                missingTrash.toString());
        Files.write(trashFile, trashedBytes);
        assertTrue(consistency().path("consistent").asBoolean());

        Path orphanTrashFile = ROOT.resolve("trash/.files/pet/images/orphan-trash.txt");
        Files.writeString(orphanTrashFile, "orphan-trash", StandardCharsets.UTF_8);
        JsonNode orphanTrash = consistency();
        assertNotNull(issue(orphanTrash, "orphan_trash_file", "path",
                "trash/.files/pet/images/orphan-trash.txt"), orphanTrash.toString());
        Files.delete(orphanTrashFile);
        assertTrue(consistency().path("consistent").asBoolean());

        HttpResponse<String> shared = post("/api/share/add",
                "{\"file_id\":\"" + cleanId + "\",\"expire_days\":7}");
        assertEquals(200, shared.statusCode(), shared.body());
        String shareId = data(shared).path("share_id").asString();

        Path shareIndex = ROOT.resolve("data/share.json");
        String originalShareJson = Files.readString(shareIndex, StandardCharsets.UTF_8);
        ObjectNode shareTree = (ObjectNode) mapper.readTree(originalShareJson);
        ArrayNode shareRecords = (ArrayNode) shareTree.get("shares");
        for (JsonNode node : shareRecords) {
            if (shareId.equals(node.path("share_id").asString())) {
                ((ObjectNode) node).put("size", node.path("size").asLong() + 1L);
            }
        }
        Files.writeString(shareIndex, mapper.writeValueAsString(shareTree), StandardCharsets.UTF_8);

        JsonNode shareReport = consistency();
        assertNotNull(issue(shareReport, "share_metadata_mismatch", "share_id", shareId),
                shareReport.toString());
        Files.writeString(shareIndex, originalShareJson, StandardCharsets.UTF_8);
        assertTrue(consistency().path("consistent").asBoolean());
    }

    @Test
    @Order(4)
    void detectsMissingCurrentBucketAndProject() throws Exception {
        Path bucket = ROOT.resolve("repository/pet");
        Path movedBucket = ROOT.resolve("repository/pet-moved");
        Files.move(bucket, movedBucket);
        try {
            JsonNode bucketReport = consistency();
            assertNotNull(issueByType(bucketReport, "bucket_missing"), bucketReport.toString());
        } finally {
            Files.move(movedBucket, bucket);
        }
        assertTrue(consistency().path("consistent").asBoolean());

        Path project = ROOT.resolve("repository/pet/images");
        Path movedProject = ROOT.resolve("repository/pet/images-moved");
        Files.move(project, movedProject);
        try {
            JsonNode projectReport = consistency();
            assertNotNull(issueByType(projectReport, "project_missing"), projectReport.toString());
        } finally {
            Files.move(movedProject, project);
        }
        assertTrue(consistency().path("consistent").asBoolean());
    }

    private JsonNode consistency() throws Exception {
        HttpResponse<String> response = send("GET", "/api/system/consistency", null);
        assertEquals(200, response.statusCode(), response.body());
        return data(response);
    }

    private String uploadId(String fileName, String content) throws Exception {
        HttpResponse<String> response = upload(fileName, content.getBytes(StandardCharsets.UTF_8));
        assertEquals(200, response.statusCode(), response.body());
        return data(response).path("file_id").asString();
    }

    private HttpResponse<String> upload(String fileName, byte[] bytes) throws Exception {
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
        HttpRequest request = builder.POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return send("GET", path, null);
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        return send("POST", path, body);
    }

    private HttpResponse<String> send(String method, String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path));
        TestAuth.apply(builder, client, mapper, port);
        if ("GET".equals(method)) {
            builder.GET();
        } else if ("DELETE".equals(method)) {
            builder.DELETE();
        } else {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private JsonNode data(HttpResponse<String> response) {
        return json(response).path("data");
    }

    private JsonNode json(HttpResponse<String> response) {
        return mapper.readTree(response.body());
    }

    private static JsonNode issue(JsonNode report, String type, String field, String value) {
        for (JsonNode issue : report.path("issues")) {
            if (type.equals(issue.path("type").asString())
                    && value.equals(issue.path(field).asString())) {
                return issue;
            }
        }
        return null;
    }

    private static JsonNode issueByType(JsonNode report, String type) {
        for (JsonNode issue : report.path("issues")) {
            if (type.equals(issue.path("type").asString())) {
                return issue;
            }
        }
        return null;
    }

    private static void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
