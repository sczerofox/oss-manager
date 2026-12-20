package org.lazy.oss.ipc;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import org.lazy.oss.common.log.Log;
import org.slf4j.Logger;

import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Windows 命名管道服务端，协议见 {@code docs/ipc-protocol.md}。
 *
 * <p>每个客户端连接可以连续发送多帧请求；每帧独立处理并返回一帧响应。连接、解析、业务异常
 * 都不会导致服务端退出。管道使用字节模式，帧长度为 4 字节小端，后跟 UTF-8 JSON。</p>
 */
public final class NamedPipeServer implements AutoCloseable {

    private static final Logger log = Log.get(NamedPipeServer.class);

    private static final int PIPE_ACCESS_DUPLEX = 0x00000003;
    private static final int PIPE_TYPE_BYTE = 0x00000000;
    private static final int PIPE_READMODE_BYTE = 0x00000000;
    private static final int PIPE_WAIT = 0x00000000;
    private static final int PIPE_REJECT_REMOTE_CLIENTS = 0x00000008;
    private static final int FILE_FLAG_FIRST_PIPE_INSTANCE = 0x00080000;
    private static final int PIPE_UNLIMITED_INSTANCES = 255;
    private static final int PIPE_BUFFER_SIZE = 64 * 1024;
    private static final int ERROR_PIPE_CONNECTED = 535;
    private static final int ERROR_NO_DATA = 232;
    private static final int ERROR_BROKEN_PIPE = 109;
    private static final int MAX_FRAME_HEADER = 4;
    private static final String PIPE_SDDL =
            "D:(A;;GA;;;SY)(A;;GA;;;BA)(A;;GRGW;;;IU)S:(ML;;NW;;;ME)";
    private static final Pointer INVALID_HANDLE_VALUE = Pointer.createConstant(-1L);
    private static final byte[] FRAMING_ERROR =
            "{\"id\":0,\"ok\":false,\"error\":{\"code\":\"OSS-006\",\"message\":\"IPC 帧格式错误\"}}"
                    .getBytes(StandardCharsets.UTF_8);
    private static final byte[] INTERNAL_ERROR =
            "{\"id\":0,\"ok\":false,\"error\":{\"code\":\"OSS-800\",\"message\":\"服务内部错误\"}}"
                    .getBytes(StandardCharsets.UTF_8);

    private final NamedPipeApi api = NamedPipeApi.INSTANCE;
    private final Advapi32 advapi = Advapi32.INSTANCE;
    private final String pipeName;
    private final int maxFrameBytes;
    private final Function<byte[], byte[]> handler;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger workerSequence = new AtomicInteger();
    private final Set<Pointer> clientHandles = ConcurrentHashMap.newKeySet();
    private final ExecutorService workers = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "oss-ipc-worker-" + workerSequence.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    });

    private volatile Pointer pendingHandle;
    private Thread acceptThread;
    private Pointer securityDescriptor;
    private SecurityAttributes securityAttributes;

    public NamedPipeServer(String pipeName, int maxFrameBytes, Function<byte[], byte[]> handler) {
        this.pipeName = pipeName;
        this.maxFrameBytes = maxFrameBytes;
        this.handler = handler;
    }

    /** 同步创建首个管道实例，之后由后台线程等待连接；创建失败会抛出异常。 */
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            ensureSecurityAttributes();
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
        Pointer first = createPipe(true);
        if (first == null) {
            running.set(false);
            freeSecurityAttributes();
            throw new IllegalStateException("无法创建 IPC 命名管道：" + pipeName
                    + "（Windows 错误码 " + Native.getLastError() + "）");
        }
        pendingHandle = first;
        acceptThread = new Thread(() -> acceptLoop(first), "oss-ipc-accept");
        acceptThread.setDaemon(true);
        acceptThread.start();
        log.info("IPC 命名管道已启动：{}", pipeName);
    }

    private void acceptLoop(Pointer pending) {
        while (running.get()) {
            if (pending == null) {
                pending = createPipe(false);
                if (pending == null) {
                    if (!running.get()) {
                        break;
                    }
                    sleepQuietly(1000);
                    continue;
                }
                pendingHandle = pending;
            }

            if (!connect(pending)) {
                int error = Native.getLastError();
                closeHandle(pending);
                if (pendingHandle == pending) {
                    pendingHandle = null;
                }
                pending = null;
                if (!running.get()) {
                    break;
                }
                if (error != ERROR_NO_DATA && error != ERROR_BROKEN_PIPE) {
                    log.debug("IPC 等待连接失败（错误码 {}）", error);
                }
                continue;
            }

            Pointer client = pending;
            pending = null;
            if (pendingHandle == client) {
                pendingHandle = null;
            }
            if (!running.get()) {
                closeClient(client);
                break;
            }
            clientHandles.add(client);
            workers.submit(() -> serve(client));
        }
        if (pending != null) {
            closeHandle(pending);
            if (pendingHandle == pending) {
                pendingHandle = null;
            }
        }
    }

    private boolean connect(Pointer handle) {
        if (api.ConnectNamedPipe(handle, null)) {
            return true;
        }
        return Native.getLastError() == ERROR_PIPE_CONNECTED;
    }

    private Pointer createPipe(boolean firstInstance) {
        SecurityAttributes attributes = securityAttributes;
        if (attributes == null) {
            throw new IllegalStateException("IPC 管道安全描述符尚未初始化");
        }
        attributes.write();
        int openMode = PIPE_ACCESS_DUPLEX
                | (firstInstance ? FILE_FLAG_FIRST_PIPE_INSTANCE : 0);
        Pointer handle = api.CreateNamedPipeW(new WString(pipeName),
                openMode,
                PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS,
                PIPE_UNLIMITED_INSTANCES,
                PIPE_BUFFER_SIZE, PIPE_BUFFER_SIZE, 0, attributes.getPointer());
        if (handle == null || INVALID_HANDLE_VALUE.equals(handle)) {
            log.warn("创建 IPC 管道实例失败：{}（错误码 {}）", pipeName, Native.getLastError());
            return null;
        }
        return handle;
    }

    private void serve(Pointer handle) {
        try {
            while (running.get()) {
                byte[] request;
                try {
                    request = readFrame(handle);
                } catch (PipeProtocolException e) {
                    writeQuietly(handle, FRAMING_ERROR);
                    log.warn("IPC 帧格式错误，断开连接：{}", e.getMessage());
                    break;
                }
                if (request == null) {
                    break;
                }

                byte[] response;
                try {
                    response = handler.apply(request);
                    if (response == null || response.length == 0) {
                        response = INTERNAL_ERROR;
                    }
                } catch (Throwable t) {
                    log.error("IPC 业务处理异常", t);
                    response = INTERNAL_ERROR;
                }
                writeFrame(handle, response);
            }
        } catch (EOFException e) {
            log.debug("IPC 客户端断开：{}", e.getMessage());
        } catch (IOException e) {
            if (running.get()) {
                log.debug("IPC 连接读写失败：{}", e.getMessage());
            }
        } catch (RuntimeException e) {
            if (running.get()) {
                log.warn("IPC 连接处理异常", e);
            }
        } finally {
            clientHandles.remove(handle);
            closeClient(handle);
        }
    }

    private byte[] readFrame(Pointer handle) throws IOException, PipeProtocolException {
        byte[] header = new byte[MAX_FRAME_HEADER];
        if (readInto(handle, header, 0, MAX_FRAME_HEADER, true) == 0) {
            return null;
        }
        long length = (header[0] & 0xFFL)
                | ((header[1] & 0xFFL) << 8)
                | ((header[2] & 0xFFL) << 16)
                | ((header[3] & 0xFFL) << 24);
        if (length <= 0 || length > maxFrameBytes || length > Integer.MAX_VALUE) {
            throw new PipeProtocolException("非法帧长度：" + length);
        }
        byte[] payload = new byte[(int) length];
        readInto(handle, payload, 0, payload.length, false);
        return payload;
    }

    private int readInto(Pointer handle, byte[] target, int offset, int length,
                         boolean allowEofAtStart) throws IOException {
        int total = 0;
        IntByReference read = new IntByReference();
        while (total < length) {
            int chunkLength = Math.min(64 * 1024, length - total);
            byte[] chunk = new byte[chunkLength];
            read.setValue(0);
            if (!api.ReadFile(handle, chunk, chunkLength, read, null)) {
                int error = Native.getLastError();
                if (error == ERROR_BROKEN_PIPE || error == ERROR_NO_DATA) {
                    if (allowEofAtStart && total == 0) {
                        return 0;
                    }
                    throw new EOFException("IPC 连接在帧中途关闭");
                }
                throw new IOException("IPC ReadFile 失败（错误码 " + error + "）");
            }
            int count = read.getValue();
            if (count <= 0) {
                if (allowEofAtStart && total == 0) {
                    return 0;
                }
                throw new EOFException("IPC 连接在帧中途关闭");
            }
            System.arraycopy(chunk, 0, target, offset + total, count);
            total += count;
        }
        return total;
    }

    private void writeFrame(Pointer handle, byte[] payload) throws IOException {
        if (payload.length <= 0 || payload.length > maxFrameBytes) {
            throw new IOException("IPC 响应帧长度非法：" + payload.length);
        }
        long length = payload.length;
        byte[] header = new byte[]{
                (byte) (length & 0xFF),
                (byte) ((length >> 8) & 0xFF),
                (byte) ((length >> 16) & 0xFF),
                (byte) ((length >> 24) & 0xFF)
        };
        writeAll(handle, header);
        writeAll(handle, payload);
    }

    private void writeAll(Pointer handle, byte[] data) throws IOException {
        int offset = 0;
        IntByReference written = new IntByReference();
        while (offset < data.length) {
            int length = Math.min(64 * 1024, data.length - offset);
            byte[] chunk = Arrays.copyOfRange(data, offset, offset + length);
            written.setValue(0);
            if (!api.WriteFile(handle, chunk, length, written, null)) {
                throw new IOException("IPC WriteFile 失败（错误码 " + Native.getLastError() + "）");
            }
            int count = written.getValue();
            if (count <= 0) {
                throw new IOException("IPC WriteFile 未写入数据");
            }
            offset += count;
        }
    }

    private void writeQuietly(Pointer handle, byte[] payload) {
        try {
            writeFrame(handle, payload);
        } catch (IOException ignored) {
            // 连接已经断开时无法再回复错误帧
        }
    }

    private void closeClient(Pointer handle) {
        try {
            api.DisconnectNamedPipe(handle);
        } catch (Throwable ignored) {
            // 连接可能已经断开
        } finally {
            closeHandle(handle);
        }
    }

    private void closeHandle(Pointer handle) {
        if (handle != null && !INVALID_HANDLE_VALUE.equals(handle)) {
            try {
                api.CloseHandle(handle);
            } catch (Throwable ignored) {
                // 忽略关闭失败
            }
        }
    }

    private void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        if (!running.getAndSet(false)) {
            return;
        }
        Pointer pending = pendingHandle;
        if (pending != null) {
            // 用一个哑连接唤醒阻塞的 ConnectNamedPipe，随后 acceptLoop 会因 running=false 退出
            try {
                Pointer dummy = api.CreateFileW(new WString(pipeName), 0xC0000000, 0, null,
                        3, 0, null);
                if (dummy != null && !INVALID_HANDLE_VALUE.equals(dummy)) {
                    api.CloseHandle(dummy);
                }
            } catch (Throwable ignored) {
                // 无法唤醒时依赖守护线程退出
            }
        }
        for (Pointer handle : List.copyOf(clientHandles)) {
            try {
                api.DisconnectNamedPipe(handle);
            } catch (Throwable ignored) {
                // worker 负责最终关闭
            }
        }
        workers.shutdownNow();
        if (acceptThread != null) {
            try {
                acceptThread.join(1500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (acceptThread == null || !acceptThread.isAlive()) {
            freeSecurityAttributes();
        }
    }

    private void ensureSecurityAttributes() {
        if (securityAttributes != null) {
            return;
        }
        PointerByReference descriptor = new PointerByReference();
        if (!advapi.ConvertStringSecurityDescriptorToSecurityDescriptorW(
                new WString(PIPE_SDDL), 1, descriptor, null)) {
            throw new IllegalStateException("生成 IPC 管道安全描述符失败（Windows 错误码 "
                    + Native.getLastError() + "）");
        }
        securityDescriptor = descriptor.getValue();
        SecurityAttributes attributes = new SecurityAttributes();
        attributes.nLength = attributes.size();
        attributes.lpSecurityDescriptor = securityDescriptor;
        attributes.bInheritHandle = 0;
        attributes.write();
        securityAttributes = attributes;
    }

    private void freeSecurityAttributes() {
        SecurityAttributes attributes = securityAttributes;
        securityAttributes = null;
        if (attributes != null) {
            attributes.lpSecurityDescriptor = null;
            attributes.write();
        }
        Pointer descriptor = securityDescriptor;
        securityDescriptor = null;
        if (descriptor != null) {
            try {
                advapi.LocalFree(descriptor);
            } catch (Throwable ignored) {
                // 忽略释放失败
            }
        }
    }

    @Structure.FieldOrder({"nLength", "lpSecurityDescriptor", "bInheritHandle"})
    public static final class SecurityAttributes extends Structure {
        public int nLength;
        public Pointer lpSecurityDescriptor;
        public int bInheritHandle;
    }

    private interface Advapi32 extends StdCallLibrary {
        Advapi32 INSTANCE = Native.load("advapi32", Advapi32.class);

        boolean ConvertStringSecurityDescriptorToSecurityDescriptorW(
                WString stringSecurityDescriptor, int stringSdRevision,
                PointerByReference securityDescriptor, IntByReference securityDescriptorSize);

        Pointer LocalFree(Pointer hMem);
    }

    /** 帧头或帧体不符合协议。 */
    private static final class PipeProtocolException extends Exception {
        private PipeProtocolException(String message) {
            super(message);
        }
    }
}
