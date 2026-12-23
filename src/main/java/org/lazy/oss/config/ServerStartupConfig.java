package org.lazy.oss.config;

import org.lazy.oss.entity.ServerEntity;
import org.lazy.oss.io.JsonStorage;
import org.lazy.oss.util.BaseUrlUtils;
import org.lazy.oss.util.HostUtils;
import org.springframework.core.env.Environment;
import org.springframework.core.env.SimpleCommandLinePropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 在 Spring 容器启动前读取 config/server.json，并把它转换成 Spring 的默认属性。
 *
 * <p>这里的默认属性优先级低于命令行参数、环境变量和测试属性，
 * 因此显式设置的 server.port（例如随机端口测试）仍然有效。</p>
 */
public final class ServerStartupConfig {

    private ServerStartupConfig() {
    }

    public record Plan(Path root, boolean enabled, String host, int port, boolean portExplicit,
                       String ipAddress, String baseUrl) {

        public Map<String, Object> defaultProperties() {
            Map<String, Object> defaults = new LinkedHashMap<>();
            if (!portExplicit) {
                defaults.put("server.port", port);
            }
            defaults.put("server.address", host);
            if (ipAddress != null && !ipAddress.isBlank()) {
                defaults.put(BaseUrlProvider.IP_ADDRESS_PROPERTY, ipAddress);
            }
            if (baseUrl != null && !baseUrl.isBlank()) {
                defaults.put(BaseUrlProvider.BASE_URL_PROPERTY, baseUrl);
            }
            if (!enabled) {
                defaults.put("spring.main.web-application-type", "none");
            }
            return defaults;
        }
    }

    public static Plan resolve(String... args) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new SimpleCommandLinePropertySource(args));
        return resolve(environment);
    }

    public static Plan resolve(Environment environment) {
        Path root = Path.of(environment.getProperty("oss.root", "./"))
                .toAbsolutePath().normalize();
        ServerEntity server = load(root.resolve("config").resolve("server.json"));

        boolean portExplicit = environment.containsProperty("server.port");
        int port = server.port();
        if (!portExplicit) {
            String ossPort = environment.getProperty("OSS_PORT");
            if (ossPort != null && !ossPort.isBlank()) {
                port = parsePort(ossPort);
            }
        }
        String ipAddress = HostUtils.validateIpAddress(server.ipAddress());
        String baseUrl = BaseUrlUtils.deriveBaseUrl(server.host(), port, ipAddress);
        return new Plan(root, server.enabled(), server.host(), port, portExplicit,
                ipAddress, baseUrl);
    }

    public static ServerEntity load(Path serverFile) {
        if (!Files.exists(serverFile)) {
            return ServerEntity.defaults();
        }
        ServerEntity entity = new JsonStorage().read(serverFile, ServerEntity.class).normalized();
        return new ServerEntity(entity.version(), entity.enabled(),
                HostUtils.validateHost(entity.host()), entity.port(),
                HostUtils.validateIpAddress(entity.ipAddress()), entity.baseUrl());
    }

    private static int parsePort(String raw) {
        try {
            int port = Integer.parseInt(raw.trim());
            if (port < 1 || port > 65535) {
                throw new NumberFormatException();
            }
            return port;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("OSS_PORT 必须是 1-65535 的整数：" + raw);
        }
    }
}
