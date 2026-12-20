package org.lazy.oss.util;

import org.junit.jupiter.api.Test;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NameUtilsTest {

    @Test
    void foldsAsciiOnly() {
        assertEquals("work", NameUtils.foldAsciiLower("WORK"));
        assertEquals("工作", NameUtils.foldAsciiLower("工作"));
        assertEquals("pet-images", NameUtils.foldAsciiLower("PET-Images"));
    }

    @Test
    void rejectsPathSeparators() {
        assertCode(ErrorCode.BUCKET_NAME_INVALID, () -> NameUtils.validateBucket("../etc"));
        assertCode(ErrorCode.BUCKET_NAME_INVALID, () -> NameUtils.validateBucket("a/b"));
        assertCode(ErrorCode.BUCKET_NAME_INVALID, () -> NameUtils.validateBucket("a\\b"));
    }

    @Test
    void rejectsReservedAndBadEndings() {
        assertCode(ErrorCode.BUCKET_NAME_INVALID, () -> NameUtils.validateBucket("CON"));
        assertCode(ErrorCode.BUCKET_NAME_INVALID, () -> NameUtils.validateBucket("con.txt"));
        assertCode(ErrorCode.BUCKET_NAME_INVALID, () -> NameUtils.validateBucket("name "));
        assertCode(ErrorCode.BUCKET_NAME_INVALID, () -> NameUtils.validateBucket("name."));
        assertCode(ErrorCode.BUCKET_NAME_INVALID, () -> NameUtils.validateBucket(""));
        assertCode(ErrorCode.BUCKET_NAME_INVALID, () -> NameUtils.validateBucket("."));
        assertCode(ErrorCode.BUCKET_NAME_INVALID, () -> NameUtils.validateBucket(".."));
    }

    @Test
    void rejectsInvisibleCharacters() {
        BizException error = assertThrows(BizException.class,
                () -> NameUtils.validateProject("im\u202Aages"));
        assertEquals(ErrorCode.PROJECT_NAME_INVALID, error.code());
        assertTrue(error.getMessage().contains("U+202A"));
    }

    @Test
    void acceptsChineseAndNormalNames() {
        NameUtils.validateBucket("pet");
        NameUtils.validateBucket("工作");
        NameUtils.validateProject("images");
        assertFalse(NameUtils.isWindowsReserved("console"));
        assertTrue(NameUtils.isWindowsReserved("CON"));
    }

    private void assertCode(ErrorCode expected, Runnable action) {
        BizException error = assertThrows(BizException.class, action::run);
        assertEquals(expected, error.code());
    }
}
