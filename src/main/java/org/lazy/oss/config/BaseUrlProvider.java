package org.lazy.oss.config;

import org.lazy.oss.util.BaseUrlUtils;
import org.lazy.oss.util.HostUtils;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * 对外展示的基地址：优先使用 config/server.json 的 ip_address（启动时映射为 oss.ip-address），
 * 拼成 {@code http://ip_address:port}；ip_address 为空或通配地址（0.0.0.0 / ::）时依次回退
 * base_url 与「监听地址 + 实际监听端口」。文件 URL 直接使用原始文件名，不做百分号编码。
 *
 * <p>中文、空格等字符原样放进 URL；客户端（浏览器 / Postman / curl）会自动编码，
 * 服务端由 Spring/Tomcat 解码后再按文件名定位，jar 内部也做了兜底解码。</p>
 */
@Component
public class BaseUrlProvider {

    public static final String BASE_URL_PROPERTY = "oss.base-url";
    public static final String IP_ADDRESS_PROPERTY = "oss.ip-address";

    private final Environment environment;

    public BaseUrlProvider(Environment environment) {
        this.environment = environment;
    }

    public String host() {
        String configured = environment.getProperty("server.address");
        return (configured == null || configured.isBlank()) ? "localhost" : configured.trim();
    }

    /** 配置的对外 IP；未配置时为空字符串。 */
    public String ipAddress() {
        String configured = environment.getProperty(IP_ADDRESS_PROPERTY);
        return configured == null ? "" : configured.trim();
    }

    public String baseUrl() {
        String ip = ipAddress();
        if (!ip.isEmpty() && !isWildcard(ip)) {
            return "http://" + HostUtils.urlHost(ip) + ":" + port();
        }
        String configured = BaseUrlUtils.normalize(
                environment.getProperty(BASE_URL_PROPERTY), port());
        if (!configured.isBlank()) {
            return configured;
        }
        return "http://" + HostUtils.urlHost(host()) + ":" + port();
    }

    /** 0.0.0.0 / :: 等通配地址不是可访问的对外地址，视为未指定。 */
    private static boolean isWildcard(String ip) {
        String value = ip.startsWith("[") && ip.endsWith("]")
                ? ip.substring(1, ip.length() - 1) : ip;
        return "0.0.0.0".equals(value)
                || "::".equals(value)
                || "0:0:0:0:0:0:0:0".equals(value);
    }

    public String filePreviewUrl(String fileName) {
        return baseUrl() + "/api/file/preview/" + fileName;
    }

    public String fileDownloadUrl(String fileName) {
        return baseUrl() + "/api/file/download/" + fileName;
    }

    public int port() {
        Integer local = environment.getProperty("local.server.port", Integer.class);
        if (local != null && local > 0) {
            return local;
        }
        Integer configured = environment.getProperty("server.port", Integer.class);
        return (configured == null || configured <= 0) ? 4122 : configured;
    }
}
