package org.lazy.oss.banner;

import org.lazy.oss.util.HostUtils;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringBootVersion;
import org.springframework.core.env.Environment;

import java.io.PrintStream;
import java.nio.file.Path;

/**
 * 启动图案。由 {@code OssManagerApplication.main} 通过 {@code SpringApplication#setBanner} 注册，
 * 因此只在真正启动时打印，单元测试不会产生噪声。
 *
 * <p>展示信息全部来自 Environment：名称 / 作者 / 版本 / 端口 / 数据根，
 * 不依赖任何业务 Bean，启动早期就能打印。</p>
 */
public class StartBanner implements Banner {

    private static final String[] LOGO = {
            "     ████     ████",
            "    ░██░██   ██░██                                       █████",
            "    ░██░░██ ██ ░██    ██████     ███████     ██████     ██░░░██    █████    ██████",
            "    ░██ ░░███  ░██   ░░░░░░██   ░░██░░░██   ░░░░░░██   ░██  ░██   ██░░░██  ░░██░░█",
            "    ░██  ░░█   ░██    ███████    ░██  ░██    ███████   ░░██████  ░███████   ░██ ░",
            "    ░██   ░    ░██   ██░░░░██    ░██  ░██   ██░░░░██    ░░░░░██  ░██░░░░    ░██",
            "    ░██        ░██  ░░████████   ███  ░██  ░░████████    █████   ░░██████  ░███",
            "    ░░         ░░    ░░░░░░░░   ░░░   ░░    ░░░░░░░░    ░░░░░     ░░░░░░   ░░░"
    };

    @Override
    public void printBanner(Environment environment, Class<?> sourceClass, PrintStream out) {
        String name = text(environment, "oss-manager.name", "oss-manager");
        String author = text(environment, "oss-manager.author", "lazy");
        String version = text(environment, "oss-manager.version", "1.0.0");
        String port = text(environment, "server.port", "4122");
        String host = text(environment, "server.address", "localhost");
        boolean disabled = "none".equalsIgnoreCase(
                text(environment, "spring.main.web-application-type", "servlet"));
        String root = resolveRoot(environment);

        out.println();
        for (String line : LOGO) {
            out.println(line);
        }
        out.println();
        out.println("    :: " + name + "  v" + version + " ::");
        out.println("    作者 " + author + "    Spring Boot " + SpringBootVersion.getVersion()
                + "    Java " + System.getProperty("java.version"));
        out.println("    监听 " + (disabled ? "已关闭（enabled=false）"
                : HostUtils.urlHost(host) + ":" + port) + "    数据根 " + root);
        out.println();
        out.flush();
    }

    private static String text(Environment environment, String key, String fallback) {
        String value = environment.getProperty(key);
        return (value == null || value.isBlank()) ? fallback : value;
    }

    private static String resolveRoot(Environment environment) {
        String configured = environment.getProperty("oss.root", "./");
        return Path.of(configured).toAbsolutePath().normalize().toString();
    }
}
