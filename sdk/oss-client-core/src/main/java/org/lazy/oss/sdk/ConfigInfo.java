package org.lazy.oss.sdk;

public record ConfigInfo(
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
}
