package org.lazy.oss.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * 读取 HTTP 请求级上下文头（X-OSS-Bucket / X-OSS-Project，UTF-8 URL 编码）并写入 ThreadLocal，
 * 请求结束后清理，避免线程复用串上下文。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class OssRequestContextFilter extends OncePerRequestFilter {

    private final JsonMapper mapper = JsonMapper.builder().build();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        if (!path.startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }
        try {
            String bucket = decodeHeader(request.getHeader(RequestContext.HEADER_BUCKET));
            String project = decodeHeader(request.getHeader(RequestContext.HEADER_PROJECT));
            if (bucket == null && project != null) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT,
                        RequestContext.HEADER_PROJECT + " 必须与 " + RequestContext.HEADER_BUCKET + " 一起使用");
            }
            if (bucket != null) {
                RequestContext.set(bucket, project);
            }
            chain.doFilter(request, response);
        } catch (BizException e) {
            writeError(response, e.code(), e.getMessage());
        } catch (IllegalArgumentException e) {
            writeError(response, ErrorCode.INVALID_ARGUMENT,
                    "上下文请求头编码非法：" + e.getMessage());
        } finally {
            RequestContext.clear();
        }
    }

    private static String decodeHeader(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        // 只做百分号解码；保留字面量 '+'，避免把 '+' 误解成空格
        String decoded = URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8).trim();
        return decoded.isEmpty() ? null : decoded;
    }

    private void writeError(HttpServletResponse response, ErrorCode code, String message) throws IOException {
        response.setStatus(code.httpStatus());
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=UTF-8");
        try {
            response.getWriter().write(mapper.writeValueAsString(
                    ApiResponse.error(code.code(), message)));
        } catch (Exception e) {
            throw new IOException("写入上下文错误响应失败", e);
        }
    }
}
