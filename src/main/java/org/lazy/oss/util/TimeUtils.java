package org.lazy.oss.util;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

/** 统一 ISO 本地时间格式（秒级），写进 JSON 供人直接读。 */
public final class TimeUtils {

    private static final DateTimeFormatter ISO_SECONDS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");

    private TimeUtils() {
    }

    public static String nowCompact() {
        return LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
    }

    public static String nowIso() {
        return LocalDateTime.now().format(ISO_SECONDS);
    }

    public static String plusDaysIso(int days) {
        return LocalDateTime.now().plusDays(days).format(ISO_SECONDS);
    }

    public static String plusSecondsIso(long seconds) {
        return LocalDateTime.now().plusSeconds(seconds).format(ISO_SECONDS);
    }

    /** 解析本地时间；空值或非法时间视为无效。 */
    public static LocalDateTime parseIso(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(value, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    public static boolean isExpired(String value) {
        LocalDateTime expiresAt = parseIso(value);
        return expiresAt == null || !expiresAt.isAfter(LocalDateTime.now());
    }
}
