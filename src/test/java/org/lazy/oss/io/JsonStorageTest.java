package org.lazy.oss.io;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.exception.BizException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonStorageTest {

    private final JsonStorage storage = new JsonStorage();

    @Test
    void writesSnakeCasePrettyJsonAndReadsItBack(@TempDir Path dir) {
        Path file = dir.resolve("config.json");
        storage.write(file, ConfigEntity.defaults());

        String text = read(file);
        assertTrue(text.contains("\"current_user\""), text);
        assertTrue(text.contains("\"max_upload_size\""), text);

        ConfigEntity loaded = storage.read(file, ConfigEntity.class).normalized();
        assertEquals(52_428_800L, loaded.maxUploadSize());
        assertEquals("zh-CN", loaded.language());
    }

    @Test
    void rejectsUnsupportedVersion(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("file.json");
        Files.writeString(file, "{\"version\":2,\"files\":[]}");

        BizException error = assertThrows(BizException.class, () -> storage.readTree(file));
        assertEquals(ErrorCode.JSON_UNSUPPORTED_VERSION, error.code());
    }

    @Test
    void rejectsCorruptJsonWithoutResetting(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("user.json");
        String original = "{\"version\":1,\"username\":";
        Files.writeString(file, original, StandardCharsets.UTF_8);

        BizException error = assertThrows(BizException.class, () -> storage.read(file, Object.class));
        assertEquals(ErrorCode.JSON_PARSE_ERROR, error.code());
        assertEquals(original, Files.readString(file), "损坏的 JSON 不能被改写");
    }

    @Test
    void leavesNoTempFiles(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("share.json");
        storage.write(file, List.of());

        try (Stream<Path> stream = Files.list(dir)) {
            assertEquals(List.of("share.json"),
                    stream.map(path -> path.getFileName().toString()).toList());
        }
    }

    private String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
