package org.lazy.oss.data.vo;

/** 重置账号结果。 */
public record UserResetVO(
        String username,
        boolean deleted,
        String message) {
}
