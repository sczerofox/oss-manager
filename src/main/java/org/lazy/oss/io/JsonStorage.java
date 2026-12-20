package org.lazy.oss.io;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.exception.BizException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import tools.jackson.core.util.DefaultIndenter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.core.util.Separators;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

/**
 * 业务 JSON 的唯一读写入口。
 *
 * <p>规则照 FMT 开发文档第 11、13 节：</p>
 * <ul>
 *   <li>只接受 version = 1，未知版本拒绝，不降级、不猜；</li>
 *   <li>解析失败就失败，不自动修复、不静默重置；</li>
 *   <li>写入先写唯一的 .tmp（pid + 序号），验证能解析后再原子替换。</li>
 * </ul>
 */
@Component
public class JsonStorage {

    private final JsonMapper mapper = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            // 旧 trash.json 没有 is_delete 字段，按 false 处理，不因缺省布尔字段启动失败
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    /** 落盘用的人类可读格式："key": value、两空格缩进、行尾 LF。 */
    private final DefaultPrettyPrinter printer = new DefaultPrettyPrinter(
            Separators.createDefaultInstance()
                    .withObjectNameValueSpacing(Separators.Spacing.AFTER)
                    .withArrayEmptySeparator(""))
            .withObjectIndenter(new DefaultIndenter("  ", "\n"))
            .withArrayIndenter(new DefaultIndenter("  ", "\n"));

    private final AtomicLong sequence = new AtomicLong();
    private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    public JsonMapper mapper() {
        return mapper;
    }

    /** 读一个带 version 的 JSON 对象，版本不受支持或损坏时抛业务异常。 */
    public JsonNode readTree(Path file) {
        if (!Files.exists(file)) {
            throw new BizException(ErrorCode.NOT_FOUND, "文件不存在：" + file);
        }
        try {
            JsonNode node = mapper.readTree(Files.readAllBytes(file));
            if (node == null || !node.isObject()) {
                throw new BizException(ErrorCode.JSON_PARSE_ERROR, "JSON 根节点不是对象：" + file);
            }
            JsonNode version = node.get("version");
            if (version == null || !version.isIntegralNumber() || version.asInt() != 1) {
                throw new BizException(ErrorCode.JSON_UNSUPPORTED_VERSION,
                        "JSON 数据版本不受支持：" + file + "（version="
                                + (version == null ? "缺失" : version.asText()) + "）");
            }
            return node;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.JSON_PARSE_ERROR, "JSON 解析失败：" + file + "，" + e.getMessage());
        }
    }

    public <T> T read(Path file, Class<T> type) {
        JsonNode node = readTree(file);
        try {
            return mapper.treeToValue(node, type);
        } catch (Exception e) {
            throw new BizException(ErrorCode.JSON_PARSE_ERROR, "JSON 结构不匹配：" + file + "，" + e.getMessage());
        }
    }

    public void write(Path file, Object value) {
        try {
            writeBytes(file, (mapper.writer().with(printer).writeValueAsString(value) + "\n")
                    .getBytes(StandardCharsets.UTF_8));
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.JSON_PARSE_ERROR, "JSON 序列化失败：" + file + "，" + e.getMessage());
        }
    }

    public void writeTree(Path file, JsonNode node) {
        try {
            writeBytes(file, (mapper.writer().with(printer).writeValueAsString(node) + "\n")
                    .getBytes(StandardCharsets.UTF_8));
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException(ErrorCode.JSON_PARSE_ERROR, "JSON 序列化失败：" + file + "，" + e.getMessage());
        }
    }

    private void writeBytes(Path file, byte[] bytes) {
        Path parent = file.toAbsolutePath().getParent();
        try {
            Files.createDirectories(parent);
        } catch (IOException e) {
            throw new BizException(ErrorCode.DIRECTORY_CREATE_FAILED,
                    "创建目录失败：" + parent + "，" + e.getMessage());
        }

        ReentrantLock lock = locks.computeIfAbsent(file.toAbsolutePath().normalize().toString(),
                key -> new ReentrantLock());
        lock.lock();
        Path tmp = null;
        try {
            tmp = parent.resolve(file.getFileName() + "." + ProcessHandle.current().pid()
                    + "." + sequence.incrementAndGet() + ".tmp");
            Files.write(tmp, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);

            // 先验证临时文件能被解析，再替换正式文件（FMT 第 11 节）
            mapper.readTree(Files.readAllBytes(tmp));

            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp = null;
        } catch (IOException e) {
            throw new BizException(ErrorCode.IO_ERROR, "写入 JSON 失败：" + file + "，" + e.getMessage());
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                    // 临时文件留着也无害，下次启动不会读它
                }
            }
            lock.unlock();
        }
    }
}
