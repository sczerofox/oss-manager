package org.lazy.oss.util;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;
import tools.jackson.databind.JsonNode;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 上传大小配置的解析与校验（支持纯字节以及 KB / MB / GB）。 */
public final class SizeUtils {

    public static final long MIN_UPLOAD_SIZE = 1_024L;                 // 1 KB
    public static final long MAX_UPLOAD_SIZE = 107_374_182_400L;       // 100 GB

    private static final Pattern SIZE_PATTERN =
            Pattern.compile("^([0-9]+)\\s*(KB|MB|GB)?$", Pattern.CASE_INSENSITIVE);

    private SizeUtils() {
    }

    /** 解析 JSON 中的 max_upload_size：接受整数字节值或带单位的字符串。 */
    public static long parseUploadSize(JsonNode value) {
        if (value == null || value.isNull()) {
            throw invalid();
        }
        if (value.isIntegralNumber()) {
            return parseText(value.toString());
        }
        if (value.isString()) {
            return parseText(value.asString());
        }
        throw invalid();
    }

    /** 校验已经换算成字节的上传上限。 */
    public static long validateUploadSize(long bytes) {
        if (bytes < MIN_UPLOAD_SIZE || bytes > MAX_UPLOAD_SIZE) {
            throw invalid();
        }
        return bytes;
    }

    private static long parseText(String raw) {
        String text = raw == null ? "" : raw.trim();
        Matcher matcher = SIZE_PATTERN.matcher(text);
        if (!matcher.matches()) {
            throw invalid();
        }

        long number;
        try {
            number = Long.parseLong(matcher.group(1));
        } catch (NumberFormatException e) {
            throw invalid();
        }

        String unit = matcher.group(2);
        long multiplier = 1L;
        if (unit != null) {
            switch (unit.toUpperCase(Locale.ROOT)) {
                case "KB" -> multiplier = 1_024L;
                case "MB" -> multiplier = 1_024L * 1_024L;
                case "GB" -> multiplier = 1_024L * 1_024L * 1_024L;
                default -> throw invalid();
            }
        }
        if (number > MAX_UPLOAD_SIZE / multiplier) {
            throw invalid();
        }
        return validateUploadSize(number * multiplier);
    }

    private static BizException invalid() {
        return new BizException(ErrorCode.INVALID_ARGUMENT,
                "max_upload_size 必须是纯字节或 KB/MB/GB 格式，范围 1KB ~ 100GB（1024 ~ 107374182400 字节）");
    }
}
