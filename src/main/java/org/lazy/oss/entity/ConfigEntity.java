package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** data/oss.db 的 config 表。字段与 FMT 开发文档第 9 节一致。 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ConfigEntity(
        int version,
        String currentUser,
        String currentBucket,
        String currentProject,
        long maxUploadSize,
        long maxLargeUploadSize,
        long uploadChunkSize,
        long uploadSessionTtlSeconds,
        int uploadMaxActivePerUser,
        String sizeUnit,
        String language,
        long tokenTtlSeconds) {

    public static final long DEFAULT_MAX_UPLOAD_SIZE = 52_428_800L;          // 50 MB
    public static final long DEFAULT_MAX_LARGE_UPLOAD_SIZE = 8_589_934_592L; // 8 GB
    public static final long DEFAULT_UPLOAD_CHUNK_SIZE = 8_388_608L;         // 8 MB
    public static final long MAX_UPLOAD_CHUNK_SIZE = 10_485_760L;            // 10 MB
    public static final long DEFAULT_UPLOAD_SESSION_TTL = 86_400L;           // 24h
    public static final long DEFAULT_TOKEN_TTL_SECONDS = 604_800L;            // 7 天

    public static ConfigEntity defaults() {
        return new ConfigEntity(1, "", "", "",
                DEFAULT_MAX_UPLOAD_SIZE, DEFAULT_MAX_LARGE_UPLOAD_SIZE, DEFAULT_UPLOAD_CHUNK_SIZE,
                DEFAULT_UPLOAD_SESSION_TTL, 4, "MB", "zh-CN", DEFAULT_TOKEN_TTL_SECONDS);
    }

    public ConfigEntity normalized() {
        ConfigEntity defaults = defaults();
        return new ConfigEntity(1,
                blankTo(currentUser, defaults.currentUser),
                blankTo(currentBucket, defaults.currentBucket),
                blankTo(currentProject, defaults.currentProject),
                maxUploadSize > 0 ? maxUploadSize : defaults.maxUploadSize,
                maxLargeUploadSize > 0 ? maxLargeUploadSize : defaults.maxLargeUploadSize,
                uploadChunkSize > 0 ? uploadChunkSize : defaults.uploadChunkSize,
                uploadSessionTtlSeconds > 0 ? uploadSessionTtlSeconds : defaults.uploadSessionTtlSeconds,
                uploadMaxActivePerUser > 0 ? uploadMaxActivePerUser : defaults.uploadMaxActivePerUser,
                blankTo(sizeUnit, defaults.sizeUnit),
                blankTo(language, defaults.language),
                tokenTtlSeconds > 0 ? tokenTtlSeconds : defaults.tokenTtlSeconds);
    }

    public ConfigEntity withCurrent(String user, String bucket, String project) {
        return new ConfigEntity(version, user, bucket, project, maxUploadSize, maxLargeUploadSize,
                uploadChunkSize, uploadSessionTtlSeconds, uploadMaxActivePerUser, sizeUnit, language,
                tokenTtlSeconds);
    }

    public ConfigEntity withTokenTtl(long value) {
        return new ConfigEntity(version, currentUser, currentBucket, currentProject, maxUploadSize,
                maxLargeUploadSize, uploadChunkSize, uploadSessionTtlSeconds, uploadMaxActivePerUser,
                sizeUnit, language, value);
    }

    public ConfigEntity withMaxUploadSize(long value) {
        return new ConfigEntity(version, currentUser, currentBucket, currentProject, value,
                maxLargeUploadSize, uploadChunkSize, uploadSessionTtlSeconds, uploadMaxActivePerUser,
                sizeUnit, language, tokenTtlSeconds);
    }

    private static String blankTo(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value;
    }
}
