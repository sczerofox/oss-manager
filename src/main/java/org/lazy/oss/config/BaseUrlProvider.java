package org.lazy.oss.config;

import org.lazy.oss.util.HostUtils;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * 对外展示的基地址：监听地址 + 实际监听端口；文件 URL 直接使用原始文件名，不做百分号编码。
 *
 * <p>中文、空格等字符原样放进 URL；客户端（浏览器 / Postman / curl）会自动编码，
 * 服务端由 Spring/Tomcat 解码后再按文件名定位，jar 内部也做了兜底解码。</p>
 */
@Component
public class BaseUrlProvider {

    private final Environment environment;

    public BaseUrlProvider(Environment environment) {
        this.environment = environment;
    }

    public String host() {
        String configured = environment.getProperty("server.address");
        return (configured == null || configured.isBlank()) ? "localhost" : configured.trim();
    }

    public String baseUrl() {
        return "http://" + HostUtils.urlHost(host()) + ":" + port();
    }

    public String filePreviewUrl(String fileName) {
        return filePreviewUrl(fileName, RequestContext.bucket(), RequestContext.project());
    }

    public String filePreviewUrl(String fileName, String bucket, String project) {
        return baseUrl() + "/api/file/preview/" + fileName + contextQuery(bucket, project);
    }

    public String fileDownloadUrl(String fileName) {
        return fileDownloadUrl(fileName, RequestContext.bucket(), RequestContext.project());
    }

    public String fileDownloadUrl(String fileName, String bucket, String project) {
        return baseUrl() + "/api/file/download/" + fileName + contextQuery(bucket, project);
    }

    /** 仅当请求携带客户端上下文时追加 bucket/project 查询参数，旧请求的链接格式保持不变。 */
    private static String contextQuery(String bucket, String project) {
        if (!RequestContext.active()) {
            return "";
        }
        String actualBucket = (bucket == null || bucket.isBlank()) ? RequestContext.bucket() : bucket;
        String actualProject = (project == null || project.isBlank()) ? RequestContext.project() : project;
        StringBuilder query = new StringBuilder("?bucket=").append(encode(actualBucket));
        if (actualProject != null && !actualProject.isBlank()) {
            query.append("&project=").append(encode(actualProject));
        }
        return query.toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8)
                .replace("+", "%20");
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
