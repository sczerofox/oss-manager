package org.lazy.oss.data.vo;

/** 登录 / 续期返回的账号信息与令牌。 */
public record LoginVO(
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
        boolean passwordSet,
        String avatar) {
}
