package org.lazy.oss.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.lazy.oss.common.ApiResponse;
import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.service.UserService;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.regex.Pattern;

/**
 * 令牌认证统一入口：除登录、创建用户、ping 和公开分享链接外，/api/** 都需要有效令牌。
 * 只接受 X-OSS-Token 请求头。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class AuthFilter extends OncePerRequestFilter {

    private static final Pattern PUBLIC_SHARE =
            Pattern.compile("^/api/share/s/[A-Za-z0-9_-]{1,64}$");
    private static final Pattern PUBLIC_TEMP_PREVIEW =
            Pattern.compile("^/api/temp/preview/[A-Za-z0-9_.-]{1,64}$");

    private final UserService userService;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public AuthFilter(UserService userService) {
        this.userService = userService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        // Servlet 映射会忽略路径参数（例如 /api;x/system/status），认证判断必须使用同样的路径。
        path = stripPathParameters(path);
        if (!path.startsWith("/api/") || isPublic(path)) {
            chain.doFilter(request, response);
            return;
        }
        try {
            userService.authenticate(extractToken(request));
            chain.doFilter(request, response);
        } catch (BizException e) {
            writeError(response, e.code());
        }
    }

    private boolean isPublic(String path) {
        return path.equals("/api/user/login")
                || path.equals("/api/user/create")
                || path.equals("/api/user/add")
                || path.equals("/api/system/ping")
                || PUBLIC_SHARE.matcher(path).matches()
                || PUBLIC_TEMP_PREVIEW.matcher(path).matches();
    }

    private String stripPathParameters(String path) {
        if (path.indexOf(';') < 0) {
            return path;
        }
        StringBuilder normalized = new StringBuilder(path.length());
        int i = 0;
        while (i < path.length()) {
            char current = path.charAt(i);
            if (current != ';') {
                normalized.append(current);
                i++;
                continue;
            }
            while (i < path.length() && path.charAt(i) != '/') {
                i++;
            }
        }
        return normalized.toString();
    }

    private String extractToken(HttpServletRequest request) {
        String token = request.getHeader("X-OSS-Token");
        return token == null || token.isBlank() ? null : token;
    }

    private void writeError(HttpServletResponse response, ErrorCode code) throws IOException {
        response.setStatus(code.httpStatus());
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=UTF-8");
        try {
            response.getWriter().write(mapper.writeValueAsString(
                    ApiResponse.error(code.code(), code.message())));
        } catch (Exception e) {
            throw new IOException("写入认证错误响应失败", e);
        }
    }
}
