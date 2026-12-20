package org.lazy.oss.sdk.internal;

import org.junit.jupiter.api.Test;
import org.lazy.oss.sdk.FileInfo;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JsonTest {
    @Test
    void parsesAndSerializesJsonValues() {
        Object value = Json.parse("{\"ok\":true,\"total\":9007199254740993,"
                + "\"name\":\"中文\\n\",\"items\":[1,2.5,null]}");
        Map<String, Object> map = Json.map(value);
        assertEquals(Boolean.TRUE, map.get("ok"));
        assertEquals(9007199254740993L, map.get("total"));
        assertEquals("中文\n", map.get("name"));
        List<Object> items = Json.list(map.get("items"));
        assertEquals(3, items.size());
        assertEquals(1L, items.get(0));
        assertEquals(2.5d, items.get(1));
        assertNull(items.get(2));
        String json = Json.stringify(map);
        assertEquals("中文\n", Json.map(Json.parse(json)).get("name"));
    }

    @Test
    void mapsSnakeCaseJsonToRecordComponents() {
        Object raw = Json.parse("{\"file_id\":\"oss-file-1\",\"file_name\":\"a.txt\","
                + "\"size\":12,\"md5\":\"abc\",\"preview_url\":\"http://x/a.txt\"}");
        FileInfo file = Json.bean(raw, FileInfo.class);
        assertEquals("oss-file-1", file.fileId());
        assertEquals("a.txt", file.fileName());
        assertEquals(12L, file.size());
        assertEquals("http://x/a.txt", file.previewUrl());
    }

    @Test
    void rejectsTrailingContent() {
        assertThrows(IllegalArgumentException.class, () -> Json.parse("{} trailing"));
    }

    @Test
    void writesEscapedStringsAndArrays() {
        String json = Json.stringify(Map.of("text", "a\"b\\c", "list", List.of("x", true)));
        assertTrue(json.contains("\"text\":\"a\\\"b\\\\c\""));
        assertTrue(json.contains("\"list\":[\"x\",true]"));
    }
}
