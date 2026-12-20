package org.lazy.oss.data.vo;

/** 账号信息（永远不含口令哈希、盐与 token）。 */
public record UserVO(
        String username,
        String userId,
        String currentBucket,
        String currentProject,
        String createdAt,
        String updatedAt,
        String lastLoginAt,
        boolean passwordSet,
        String avatar) {
}
