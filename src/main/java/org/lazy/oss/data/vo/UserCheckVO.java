package org.lazy.oss.data.vo;

/**
 * IPC 用户信息检测结果。
 *
 * <p>message 是给 CLI 直接展示的文本，例如：
 * {@code 用户信息是否正常: 正常，用户名: lazy}</p>
 */
public record UserCheckVO(
        boolean normal,
        String username,
        String message,
        boolean passwordChanged) {
}
