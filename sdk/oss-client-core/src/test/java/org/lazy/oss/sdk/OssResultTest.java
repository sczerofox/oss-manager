package org.lazy.oss.sdk;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OssResultTest {
    @Test
    void exposesDataForSuccess() {
        OssResult<String> result = OssResult.ok("value");
        assertTrue(result.isOk());
        assertEquals("value", result.data());
        assertEquals("value", result.orThrow());
    }

    @Test
    void throwsTheErrorForFailure() {
        OssError error = OssError.local("OSS-002", "missing");
        OssResult<Object> result = OssResult.fail(error);
        assertTrue(result.isFailure());
        OssException exception = assertThrows(OssException.class, result::orThrow);
        assertEquals("OSS-002", exception.error().code());
        assertEquals(error, exception.error());
    }
}
