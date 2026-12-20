package org.lazy.oss.common.log;

import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.FileAppender;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

/**
 * oss.log 专用 appender：文件超过 {@code maxBytes}（默认 5MB）时，
 * 关闭流、只保留最新 {@code keepLines} 行（默认 50 行）、再以追加模式重新打开。
 *
 * <p>不在日志目录里额外留备份文件，定期由 appender 自己裁剪。
 * 裁剪与写入都在同一个 appender 实例上同步，避免多线程写日志时互相踩。</p>
 */
public class SizeCappedFileAppender extends FileAppender<ILoggingEvent> {

    private long maxBytes = 5L * 1024 * 1024;
    private int keepLines = 50;

    public void setMaxBytes(long maxBytes) {
        this.maxBytes = maxBytes;
    }

    public void setKeepLines(int keepLines) {
        this.keepLines = keepLines;
    }

    @Override
    protected synchronized void subAppend(ILoggingEvent event) {
        try {
            trimIfNeeded();
        } catch (IOException e) {
            addError("裁剪 oss.log 失败", e);
        }
        super.subAppend(event);
    }

    private void trimIfNeeded() throws IOException {
        String file = getFile();
        if (file == null || file.isBlank()) {
            return;
        }
        Path path = Path.of(file);
        if (!Files.exists(path) || Files.size(path) <= maxBytes) {
            return;
        }

        closeOutputStream();
        List<String> lines = Files.readAllLines(path, StandardCharsets.UTF_8);
        int from = Math.max(0, lines.size() - keepLines);
        List<String> tail = List.copyOf(lines.subList(from, lines.size()));
        Files.write(path, tail, StandardCharsets.UTF_8,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        openFile(file);
        addInfo("oss.log 超过 " + maxBytes + " 字节，已只保留最新 " + keepLines + " 行");
    }
}
