package org.lazy.oss.util;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;

import java.net.URI;
import java.net.URISyntaxException;

/** URL 上传来源的解析规则，与 FMT 的 URL 上传约束保持一致。 */
public final class UrlUtils {

    private UrlUtils() {
    }

    /** 只接受 http/https，拒绝缺少主机、带用户名密码或端口非法的 URL。 */
    public static URI parseHttpUrl(String source) {
        if (source == null || source.isBlank()) {
            throw new BizException(ErrorCode.URL_INVALID, "缺少上传来源 URL");
        }
        URI uri;
        try {
            uri = new URI(source.trim());
        } catch (URISyntaxException e) {
            throw new BizException(ErrorCode.URL_INVALID, "URL 格式非法：" + source);
        }
        String scheme = uri.getScheme();
        if (scheme == null
                || (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https"))) {
            throw new BizException(ErrorCode.URL_INVALID,
                    "只支持 http:// 与 https:// 的来源：" + source);
        }
        if (uri.getRawUserInfo() != null) {
            throw new BizException(ErrorCode.URL_INVALID, "URL 不支持带用户名密码的形式");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new BizException(ErrorCode.URL_INVALID, "URL 缺少主机名：" + source);
        }
        int port = uri.getPort();
        if (port != -1 && (port < 1 || port > 65535)) {
            throw new BizException(ErrorCode.URL_INVALID, "URL 端口非法：" + port);
        }
        try {
            // 原始中文等非 ASCII 字符转为百分号编码后再交给 HttpClient。
            return new URI(uri.toASCIIString());
        } catch (URISyntaxException e) {
            throw new BizException(ErrorCode.URL_INVALID, "URL 格式非法：" + source);
        }
    }

    /** 取 URL 路径最后一段作为文件名；无法推断时返回空串，由上层报 FILE_NAME_EMPTY。 */
    public static String fileNameOf(URI uri) {
        String path = uri.getPath();
        if (path == null || path.isEmpty() || path.endsWith("/")) {
            return "";
        }
        int slash = path.lastIndexOf('/');
        return slash >= 0 ? path.substring(slash + 1) : path;
    }
}
