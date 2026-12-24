package org.lazy.oss.sdk.internal;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import org.lazy.oss.sdk.DownloadLocation;
import org.lazy.oss.sdk.OssClientConfig;
import org.lazy.oss.sdk.OssError;
import org.lazy.oss.sdk.OssResult;

import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** Windows named-pipe transport for the oss-manager IPC protocol v2. */
public final class PipeTransport implements Transport {
    private static final int GENERIC_READ = 0x80000000;
    private static final int GENERIC_WRITE = 0x40000000;
    private static final int OPEN_EXISTING = 3;
    private static final int MAX_FRAME = 64 * 1024 * 1024;

    private interface Kernel32 extends Library {
        Kernel32 INSTANCE = Native.load("kernel32", Kernel32.class);

        Pointer CreateFileW(WString name, int access, int share, Pointer security,
                            int disposition, int flags, Pointer template);

        boolean ReadFile(Pointer handle, byte[] buffer, int length, IntByReference read, Pointer overlapped);

        boolean WriteFile(Pointer handle, byte[] buffer, int length, IntByReference written, Pointer overlapped);

        boolean CloseHandle(Pointer handle);

        boolean WaitNamedPipeW(WString name, int timeout);

        int GetLastError();
    }

    private final OssClientConfig config;
    private final Object lock = new Object();
    private Pointer handle;
    private long nextId = 1;

    public PipeTransport(OssClientConfig config) {
        this.config = config;
    }

    @Override
    public String mode() {
        return "pipe";
    }

    @Override
    public OssResult<Object> execute(String op, Map<String, Object> args, String token) {
        return exchange(op, args, token);
    }

    @Override
    public OssResult<Object> uploadNormal(Path path, byte[] bytes, String fileName, String name,
                                          String md5, String project, String token) {
        Path temp = null;
        try {
            Path source;
            String effectiveName = name;
            if (bytes != null) {
                temp = Files.createTempFile("oss-sdk-", ".upload");
                Files.write(temp, bytes);
                source = temp;
                if (effectiveName == null || effectiveName.isBlank()) {
                    effectiveName = fileName;
                }
            } else {
                source = path.toAbsolutePath();
            }
            Map<String, Object> args = new LinkedHashMap<>();
            args.put("source", source.toString());
            if (effectiveName != null && !effectiveName.isBlank()) {
                args.put("name", effectiveName);
            }
            // 桶固定使用服务端当前上下文，不发送 bucket；project 非空时指定目标 Project
            if (project != null && !project.isBlank()) {
                args.put("project", project);
            }
            return exchange("file.upload", args, token);
        } catch (IOException e) {
            return OssResult.fail(OssError.local("OSS-800", "准备上传文件失败：" + e.getMessage()));
        } finally {
            if (temp != null) {
                try {
                    Files.deleteIfExists(temp);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            }
        }
    }

    @Override
    public OssResult<Object> uploadBigDirect(Path path, String name, String md5, String token) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("source", path.toAbsolutePath().toString());
        if (name != null && !name.isBlank()) {
            args.put("name", name);
        }
        if (md5 != null && !md5.isBlank()) {
            args.put("md5", md5);
        }
        return exchange("file.upload_big", args, token);
    }

    @Override
    public OssResult<Object> uploadChunk(String uploadId, int index, byte[] data, String token) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("upload_id", uploadId);
        args.put("index", index);
        args.put("data_base64", Base64.getEncoder().encodeToString(data));
        return exchange("bigfile.upload_chunk", args, token);
    }

    @Override
    public OssResult<byte[]> preview(String identifier, String token) {
        return OssResult.fail(OssError.local("OSS-800", "命名管道模式不支持 preview，请使用 HTTP 模式"));
    }

    @Override
    public OssResult<DownloadLocation> download(String identifier, Path target, String token) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("identifier", identifier);
        OssResult<Object> result = exchange("file.download", args, token);
        if (result.isFailure()) {
            return OssResult.fail(result.error());
        }
        DownloadLocation location = location(Json.map(result.data()));
        if (target != null) {
            try {
                copyFromServer(Paths.get(location.path()), target);
            } catch (IOException e) {
                return OssResult.fail(OssError.local("OSS-800", "复制下载文件失败：" + e.getMessage()));
            }
            return OssResult.ok(new DownloadLocation(location.fileId(), location.fileName(),
                    location.bucket(), location.project(), location.size(), location.md5(),
                    location.mimeType(), target.toString()));
        }
        return OssResult.ok(location);
    }

    @Override
    public OssResult<DownloadLocation> shareDownload(String shareToken, Path target) {
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("token", shareToken);
        OssResult<Object> result = exchange("share.download", args, null);
        if (result.isFailure()) {
            return OssResult.fail(result.error());
        }
        Map<String, Object> data = Json.map(result.data());
        String serverPath = text(data.get("path"));
        String fileName = text(data.get("file_name"));
        String mimeType = text(data.get("mime_type"));
        long size = number(data.get("size"));
        if (target != null && serverPath != null) {
            try {
                copyFromServer(Paths.get(serverPath), target);
            } catch (IOException e) {
                return OssResult.fail(OssError.local("OSS-800", "复制分享文件失败：" + e.getMessage()));
            }
            return OssResult.ok(new DownloadLocation(null, fileName, null, null, size, null,
                    mimeType, target.toString()));
        }
        return OssResult.ok(new DownloadLocation(null, fileName, null, null, size, null,
                mimeType, serverPath));
    }

    private static void copyFromServer(Path source, Path target) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
    }

    private static DownloadLocation location(Map<String, Object> data) {
        return new DownloadLocation(text(data.get("file_id")), text(data.get("file_name")),
                text(data.get("bucket")), text(data.get("project")), number(data.get("size")),
                text(data.get("md5")), text(data.get("mime_type")), text(data.get("path")));
    }

    private OssResult<Object> exchange(String op, Map<String, Object> args, String token) {
        synchronized (lock) {
            IOException last = null;
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    ensureConnected();
                    Map<String, Object> request = new LinkedHashMap<>();
                    request.put("id", nextId++);
                    request.put("op", op);
                    request.put("args", args == null ? Map.of() : args);
                    if (token != null && !token.isBlank()) {
                        request.put("token", token);
                    }
                    writeFrame(Json.stringify(request));
                    String response = readFrame();
                    return parseResponse(response);
                } catch (IOException e) {
                    last = e;
                    close();
                }
            }
            String message = last == null ? "命名管道通讯失败" : last.getMessage();
            return OssResult.fail(OssError.local("OSS-800", message));
        }
    }

    private void ensureConnected() throws IOException {
        if (handle != null) {
            return;
        }
        String pipeName = config.resolvedPipeName();
        long deadline = System.nanoTime() + config.connectTimeout().toNanos();
        int lastError = 0;
        while (true) {
            Pointer opened = Kernel32.INSTANCE.CreateFileW(new WString(pipeName),
                    GENERIC_READ | GENERIC_WRITE, 0, null, OPEN_EXISTING, 0, null);
            if (opened != null && Pointer.nativeValue(opened) != -1L) {
                handle = opened;
                break;
            }
            lastError = Kernel32.INSTANCE.GetLastError();
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new IOException("无法连接命名管道 " + pipeName + "（错误码 " + lastError + "）");
            }
            long millis = Math.min(500, Math.max(1, remaining / 1_000_000));
            Kernel32.INSTANCE.WaitNamedPipeW(new WString(pipeName), (int) millis);
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("连接命名管道被中断");
            }
        }
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("id", 0L);
        request.put("op", "hello");
        request.put("args", Map.of());
        writeFrame(Json.stringify(request));
        Map<String, Object> hello = Json.map(Json.parse(readFrame()));
        Object ok = hello.get("ok");
        if (!(ok instanceof Boolean flag) || !flag) {
            Map<String, Object> error = Json.map(hello.get("error"));
            throw new IOException("IPC hello 失败：" + text(error.get("message")));
        }
        Map<String, Object> data = Json.map(hello.get("data"));
        Object version = data.get("protocol_version");
        if (!(version instanceof Number number) || number.intValue() < 2) {
            throw new IOException("命名管道协议版本不支持：" + version + "（需要 v2）");
        }
    }

    private void writeFrame(String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        byte[] header = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(body.length).array();
        writeAll(header);
        writeAll(body);
    }

    private String readFrame() throws IOException {
        byte[] header = readAll(4);
        int length = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt();
        if (length <= 0 || length > MAX_FRAME) {
            throw new IOException("非法 IPC 帧长度：" + length);
        }
        return new String(readAll(length), StandardCharsets.UTF_8);
    }

    private void writeAll(byte[] data) throws IOException {
        int offset = 0;
        while (offset < data.length) {
            byte[] chunk = offset == 0 && data.length <= 65536
                    ? data
                    : java.util.Arrays.copyOfRange(data, offset, Math.min(data.length, offset + 65536));
            IntByReference written = new IntByReference();
            boolean ok = Kernel32.INSTANCE.WriteFile(handle, chunk, chunk.length, written, null);
            if (!ok) {
                throw new IOException("WriteFile 失败：" + Kernel32.INSTANCE.GetLastError());
            }
            if (written.getValue() <= 0) {
                throw new IOException("WriteFile 写入 0 字节");
            }
            offset += written.getValue();
        }
    }

    private byte[] readAll(int length) throws IOException {
        byte[] result = new byte[length];
        int offset = 0;
        while (offset < length) {
            byte[] buffer = new byte[Math.min(65536, length - offset)];
            IntByReference read = new IntByReference();
            boolean ok = Kernel32.INSTANCE.ReadFile(handle, buffer, buffer.length, read, null);
            if (!ok) {
                throw new IOException("ReadFile 失败：" + Kernel32.INSTANCE.GetLastError());
            }
            if (read.getValue() == 0) {
                throw new EOFException("命名管道已关闭");
            }
            System.arraycopy(buffer, 0, result, offset, read.getValue());
            offset += read.getValue();
            if (offset > length) {
                throw new IOException("命名管道读取越界");
            }
        }
        return result;
    }

    private static OssResult<Object> parseResponse(String json) {
        Map<String, Object> response = Json.map(Json.parse(json));
        Object ok = response.get("ok");
        if (ok instanceof Boolean flag && flag) {
            return OssResult.ok(response.get("data"));
        }
        Map<String, Object> error = Json.map(response.get("error"));
        return OssResult.fail(OssError.of(text(error.get("code")),
                text(error.get("message")), 0));
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static long number(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    @Override
    public void close() {
        synchronized (lock) {
            if (handle != null) {
                Kernel32.INSTANCE.CloseHandle(handle);
                handle = null;
            }
        }
    }
}
