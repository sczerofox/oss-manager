package org.lazy.oss.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * data/oss.db 的 user_account 表：单用户文件，字段平铺在根上（与 FMT 第 18 节一致）。
 * 口令只存 PBKDF2 摘要；token 预留给后续 HTTP 认证。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record UserEntity(
        int version,
        String userId,
        String username,
        String passwordHash,
        String passwordSalt,
        String token,
        String tokenIssuedAt,
        String tokenExpiresAt,
        String currentBucket,
        String currentProject,
        String createdAt,
        String updatedAt,
        String lastLoginAt,
        boolean passwordChanged,
        String avatar) {

    public static UserEntity empty() {
        return new UserEntity(1, null, null, null, null, null, null, null,
                null, null, null, null, null, false, "");
    }

    /** 旧 user.json 没有 avatar 字段时按空字符串处理。 */
    public String avatarOrEmpty() {
        return avatar == null ? "" : avatar;
    }

    public boolean hasAccount() {
        return username != null && !username.isBlank();
    }

    public UserEntity withCurrent(String bucket, String project) {
        return new UserEntity(version, userId, username, passwordHash, passwordSalt, token,
                tokenIssuedAt, tokenExpiresAt, bucket, project, createdAt, updatedAt, lastLoginAt,
                passwordChanged, avatarOrEmpty());
    }

    /** 首次修改口令：替换摘要与盐，保留 token 与上下文，并标记口令已修改。 */
    public UserEntity withPassword(String newHash, String newSalt, String updatedAt) {
        return new UserEntity(version, userId, username, newHash, newSalt, token,
                tokenIssuedAt, tokenExpiresAt, currentBucket, currentProject, createdAt, updatedAt,
                lastLoginAt, true, avatarOrEmpty());
    }

    /** 登录后更新时间戳；可以复用原 token，也可以写入新 token。 */
    public UserEntity withLogin(String newToken, String issuedAt, String expiresAt, String now) {
        return new UserEntity(version, userId, username, passwordHash, passwordSalt, newToken,
                issuedAt, expiresAt, currentBucket, currentProject, createdAt, now, now,
                passwordChanged, avatarOrEmpty());
    }

    /** 续期：轮换 token，不改变最后登录时间。 */
    public UserEntity withSession(String newToken, String issuedAt, String expiresAt, String now) {
        return new UserEntity(version, userId, username, passwordHash, passwordSalt, newToken,
                issuedAt, expiresAt, currentBucket, currentProject, createdAt, now, lastLoginAt,
                passwordChanged, avatarOrEmpty());
    }

    /** 写入头像预览链接；其他字段保持不变。 */
    public UserEntity withAvatar(String newAvatar) {
        return new UserEntity(version, userId, username, passwordHash, passwordSalt, token,
                tokenIssuedAt, tokenExpiresAt, currentBucket, currentProject, createdAt, updatedAt,
                lastLoginAt, passwordChanged, newAvatar == null ? "" : newAvatar);
    }
}
