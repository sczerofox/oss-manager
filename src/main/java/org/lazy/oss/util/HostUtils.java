package org.lazy.oss.util;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/** 监听地址校验与 URL 展示格式化。 */
public final class HostUtils {

    private static final int MAX_HOST_LENGTH = 253;
    private static final Pattern HOSTNAME = Pattern.compile(
            "^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?"
                    + "(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$");

    private HostUtils() {
    }

    /**
     * 校验监听地址并返回规范化值。支持 localhost、主机名、IPv4 和 IPv6 字面量；
     * IPv6 传入 {@code [::1]} 时会去掉方括号后保存。
     */
    public static String validateHost(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "server_host 不能为空");
        }
        String host = raw.trim();
        if (host.length() > MAX_HOST_LENGTH) {
            throw invalid(raw);
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
            if (!host.contains(":")) {
                throw invalid(raw);
            }
        }
        if (host.chars().anyMatch(ch -> ch <= 0x20 || ch == 0x7f)
                || host.contains("/") || host.contains("\\") || host.contains("@")
                || host.contains("?") || host.contains("#") || host.contains("*")
                || host.contains("%")) {
            throw invalid(raw);
        }
        if (host.contains(":")) {
            if (!host.matches("[0-9A-Fa-f:.]+")) {
                throw invalid(raw);
            }
            try {
                InetAddress.getByName(host);
            } catch (UnknownHostException e) {
                throw invalid(raw);
            }
            return host;
        }
        if (!HOSTNAME.matcher(host).matches()) {
            throw invalid(raw);
        }
        if (host.matches("[0-9.]+")) {
            try {
                InetAddress.getByName(host);
            } catch (UnknownHostException e) {
                throw invalid(raw);
            }
        }
        return host;
    }

    /** 通配/不可直接访问的地址：0.0.0.0、:: 及其展开形式。 */
    public static boolean isWildcardHost(String raw) {
        if (raw == null) {
            return false;
        }
        String host = raw.trim();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        return "0.0.0.0".equals(host) || "::".equals(host) || "::0".equals(host)
                || "0:0:0:0:0:0:0:0".equals(host);
    }

    /**
     * 校验对外展示的 ip_address：空字符串表示回退监听 host；非空必须是合法 IP 或主机名。
     * 返回值已去掉首尾空白（IPv6 去掉方括号）。
     */
    public static String validateIpAddress(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        try {
            return validateHost(raw);
        } catch (BizException e) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "ip_address 无效：" + raw);
        }
    }

    /** 生成 URL 中的 host 部分；IPv6 使用方括号包裹。 */
    public static String urlHost(String raw) {
        if (raw == null) {
            return "";
        }
        String host = raw.trim();
        if (host.startsWith("[") && host.endsWith("]")) {
            return host;
        }
        return host.contains(":") ? "[" + host + "]" : host;
    }

    private static BizException invalid(String raw) {
        return new BizException(ErrorCode.INVALID_ARGUMENT, "无效的监听地址：" + raw);
    }
}
