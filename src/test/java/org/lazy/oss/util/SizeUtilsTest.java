package org.lazy.oss.util;

import org.junit.jupiter.api.Test;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SizeUtilsTest {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void parsesNumericBytesAndUnits() {
        assertEquals(52_428_800L, parse("52428800"));
        assertEquals(1_024L, parse("\"1KB\""));
        assertEquals(10_485_760L, parse("\"10 MB\""));
        assertEquals(1_073_741_824L, parse("\"1 gb\""));
        assertEquals(107_374_182_400L, parse("\"100GB\""));
    }

    @Test
    void acceptsConfiguredBoundaries() {
        assertEquals(1_024L, parse("1024"));
        assertEquals(1_024L, parse("\"1KB\""));
        assertEquals(107_374_182_400L, parse("107374182400"));
    }

    @Test
    void rejectsInvalidValuesWithInvalidArgument() {
        String[] invalid = {
                "null", "true", "1.5", "[]", "{}", "\"\"",
                "\"1023\"", "\"0\"", "\"-1\"", "\"1.5MB\"", "\"10TB\"",
                "\"101GB\"", "\"999999999999999999999999\"", "\"10MB extra\"", "\"1MB2\""
        };
        for (String json : invalid) {
            BizException error = assertThrows(BizException.class, () -> parse(json), json);
            assertEquals(ErrorCode.INVALID_ARGUMENT, error.code(), json);
        }
        BizException nullNode = assertThrows(BizException.class,
                () -> SizeUtils.parseUploadSize(null));
        assertEquals(ErrorCode.INVALID_ARGUMENT, nullNode.code());
    }

    private long parse(String json) {
        return SizeUtils.parseUploadSize(mapper.readTree(json));
    }
}
