package org.lazy.oss.sdk;

public record LoginInfo(
        String username,
        String userId,
        String token,
        String tokenIssuedAt,
        String tokenExpiresAt,
        String currentBucket,
        String currentProject,
        String createdAt,
        String updatedAt,
        String lastLoginAt,
        boolean passwordSet) {
}
