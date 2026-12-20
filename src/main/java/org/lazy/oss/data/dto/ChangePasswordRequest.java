package org.lazy.oss.data.dto;

/** 修改口令请求；必须提供旧口令。 */
public record ChangePasswordRequest(String username, String oldPassword, String newPassword) {
}
