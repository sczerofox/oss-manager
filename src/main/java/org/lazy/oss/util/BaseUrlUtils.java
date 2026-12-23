package org.lazy.oss.util;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;

import java.net.URI;
import java.util.Locale;

/**
 * 对外基地址 base_url 的校验与规范化。
 *
 * <p>支持两种写法：</p>
 * <ul>
 *   <li>完整地址：{@code http://172.20.10.10:4122} 或 {@code https://files.example.com}（原样使用，去掉末尾 /）</li>
 *   <li>裸主机：{@code 172.20.10.10} / {@code 172.20.10.10:4122}，自动补 {@code http://}，未写端口时使用服务配置端口</li>
 * </ul>
 * <p>空字符串表示不启用 base_url，调用方回退到 {@code http://<host>:<port>}。</p>
 */
public final class BaseUrlUtils {

    private BaseUrlUtils() {
    }

    /**
     * 按配置推导 base_url：ip_address 非空时为 {@code http://<ip_address>:<port>}，
     * ip_address 为空时回退为 {@code http://<host>:<port>}（host 为空按 localhost）。
     */
    public static String deriveBaseUrl(String host, int port, String ipAddress) {
        String ip = ipAddress == null ? "" : ipAddress.trim();
        String authority = ip.isEmpty()
                ? HostUtils.validateHost(host == null || host.isBlank() ? "localhost" : host)
                : HostUtils.validateIpAddress(ip);
        return "http://" + HostUtils.urlHost(authority) + ":" + port;
    }

    public static String normalize(String raw, int serverPort) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = raw.trim();
        boolean hasScheme = text.contains("://");
        URI uri;
        try {
            uri = URI.create(hasScheme ? text : "http://" + text);
        } catch (IllegalArgumentException e) {
            throw invalid(raw);
        }
        String scheme = uri.getScheme();
        if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
            throw invalid(raw);
        }
        if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw invalid(raw);
        }
        String rawHost = uri.getHost();
        if (rawHost == null || rawHost.isBlank()) {
            throw invalid(raw);
        }
        String host;
        try {
            host = HostUtils.validateHost(rawHost);
        } catch (BizException e) {
            throw invalid(raw);
        }
        String path = uri.getRawPath();
        int uriPort = uri.getPort();
        if (uriPort != -1 && (uriPort < 1 || uriPort > 65535)) {
            throw invalid(raw);
        }
        if (!hasScheme) {
            // 裸主机只允许 host 或 host:port，不允许附带路径
            if (path != null && !path.isEmpty() && !"/".equals(path)) {
                throw invalid(raw);
            }
        }
        int port = uriPort;
        if (!hasScheme && port == -1) {
            port = serverPort;
        }
        if (port != -1 && (port < 1 || port > 65535)) {
            throw invalid(raw);
        }
        StringBuilder out = new StringBuilder();
        out.append(scheme.toLowerCase(Locale.ROOT)).append("://").append(HostUtils.urlHost(host));
        if (port != -1) {
            out.append(':').append(port);
        }
        if (path != null && !path.isBlank() && !"/".equals(path)) {
            String trimmed = path;
            while (trimmed.endsWith("/")) {
                trimmed = trimmed.substring(0, trimmed.length() - 1);
            }
            if (!trimmed.isEmpty()) {
                out.append(trimmed);
            }
        }
        return out.toString();
    }

    private static BizException invalid(String raw) {
        return new BizException(ErrorCode.INVALID_ARGUMENT,
                "base_url 无效：" + raw + "（支持 http://host:port、https://host/path，或直接写主机/IP 如 172.20.10.10）");
    }
}
