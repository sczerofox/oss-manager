package org.lazy.oss.data.dto;

/** 修改登录令牌有效期（秒）。 */
public record UpdateTokenTtlRequest(Long tokenTtlSeconds) {
}
