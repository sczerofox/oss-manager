package org.lazy.oss.sdk;

public record UserInfo(
        String username,
        String userId,
        String currentBucket,
        String currentProject,
        String createdAt,
        String updatedAt,
        String lastLoginAt,
        boolean passwordSet) {
}
