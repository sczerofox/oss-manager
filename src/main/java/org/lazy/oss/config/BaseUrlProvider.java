package org.lazy.oss.config;

import org.lazy.oss.util.BaseUrlUtils;
import org.lazy.oss.util.HostUtils;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.URI;

/**
 * 对外展示的基地址（运行时拼接）：
 * <ol>
 *   <li>ip_address 非空且非通配（0.0.0.0 / ::）→ {@code http://ip_address:port}</li>
 *   <li>否则监听 host 非空且非通配 → {@code http://host:port}</li>
 *   <li>否则使用配置的 base_url（非通配时）</li>
 *   <li>最后兜底为 {@code http://host:port}</li>
 * </ol>
 * config/server.json 中的 base_url 字段为派生展示值（http://ip_address:port，ip_address 为空用 host）。
 * 文件 URL 直接使用原始文件名，不做百分号编码。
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
        if (!ip.isEmpty() && !HostUtils.isWildcardHost(ip)) {
            return "http://" + HostUtils.urlHost(ip) + ":" + port();
        }
        String listenHost = host();
        if (!listenHost.isEmpty() && !HostUtils.isWildcardHost(listenHost)) {
            return "http://" + HostUtils.urlHost(listenHost) + ":" + port();
        }
        String configured = BaseUrlUtils.normalize(
                environment.getProperty(BASE_URL_PROPERTY), port());
        if (!configured.isBlank() && !isWildcardUrl(configured)) {
            return configured;
        }
        return "http://" + HostUtils.urlHost(listenHost.isEmpty() ? "localhost" : listenHost)
                + ":" + port();
    }

    private static boolean isWildcardUrl(String url) {
        try {
            return HostUtils.isWildcardHost(URI.create(url).getHost());
        } catch (RuntimeException e) {
            return true;
        }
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
