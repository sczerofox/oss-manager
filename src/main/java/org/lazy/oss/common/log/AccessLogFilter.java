package org.lazy.oss.common.log;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * 访问日志：每个请求往 log/web.log 写两行。
 *
 * <pre>
 * ---&gt; http://localhost:4122/api/trash/empty?force=true&amp;time=20261212023506   force: true   time: 20261212023506
 * &lt;--- 200 OK
 * </pre>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AccessLogFilter extends OncePerRequestFilter {

    /** 独立 logger：只进 web.log，不污染 oss.log。 */
    private static final Logger log = LoggerFactory.getLogger("org.lazy.oss.web");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String query = request.getQueryString();
        String url = request.getRequestURL().toString();
        if (query != null && !query.isEmpty()) {
            url = url + "?" + query;
        }

        StringBuilder line = new StringBuilder("---> ").append(url);
        appendQuery(line, query);
        log.info(line.toString());

        try {
            chain.doFilter(request, response);
        } finally {
            int status = response.getStatus();
            log.info("<--- {} {}", status, status < 400 ? "OK" : "ERROR");
        }
    }

    private void appendQuery(StringBuilder line, String query) {
        if (query == null || query.isEmpty()) {
            return;
        }
        for (String pair : query.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String key = eq < 0 ? pair : pair.substring(0, eq);
            String value = eq < 0 ? "" : pair.substring(eq + 1);
            line.append("   ").append(decode(key)).append(": ").append(decode(value));
        }
    }

    private String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return value;
        }
    }
}
