package org.lazy.oss.common.log;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.encoder.PatternLayoutEncoder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SizeCappedFileAppenderTest {

    @Test
    void trimsToLatestLinesWhenExceedingLimit(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("oss.log");
        Handle handle = appender(file, 512, 5);
        try {
            for (int i = 0; i < 300; i++) {
                handle.logger().info("line-" + i + "-" + "x".repeat(40));
            }
        } finally {
            handle.appender().stop();
        }

        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertTrue(lines.size() <= 16, "裁剪后应只保留少量行，实际 " + lines.size());
        assertTrue(lines.get(lines.size() - 1).contains("line-299"), "最后一条必须保留");
        assertFalse(lines.get(0).contains("line-0-"), "最旧的内容必须被清除");
        assertTrue(Files.size(file) < 512 + 200, "裁剪后文件应回到上限附近");
    }

    @Test
    void keepsAllLinesWhenBelowLimit(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("oss.log");
        Handle handle = appender(file, 1024 * 1024, 50);
        try {
            for (int i = 0; i < 10; i++) {
                handle.logger().info("line-" + i);
            }
        } finally {
            handle.appender().stop();
        }

        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertEquals(10, lines.size());
        assertTrue(lines.get(0).contains("line-0"));
        assertTrue(lines.get(9).contains("line-9"));
    }

    private Handle appender(Path file, long maxBytes, int keepLines) {
        LoggerContext context = new LoggerContext();
        context.setMDCAdapter(new org.slf4j.helpers.BasicMDCAdapter());
        context.start();

        SizeCappedFileAppender appender = new SizeCappedFileAppender();
        appender.setContext(context);
        appender.setFile(file.toString());
        appender.setMaxBytes(maxBytes);
        appender.setKeepLines(keepLines);

        PatternLayoutEncoder encoder = new PatternLayoutEncoder();
        encoder.setContext(context);
        encoder.setPattern("%msg%n");
        encoder.start();
        appender.setEncoder(encoder);
        appender.start();

        Logger logger = context.getLogger("test-" + file.getFileName());
        logger.setAdditive(false);
        logger.setLevel(Level.INFO);
        logger.addAppender(appender);
        return new Handle(logger, appender);
    }

    private record Handle(Logger logger, SizeCappedFileAppender appender) {
    }
}
