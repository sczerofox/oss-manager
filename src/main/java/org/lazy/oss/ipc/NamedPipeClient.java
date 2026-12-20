package org.lazy.oss.ipc;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;

import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;

/**
 * 命名管道客户端，供测试和协议验证使用；os-manager-cli.exe 可按
 * {@code docs/ipc-protocol.md} 用任意语言实现同样的帧格式。
 */
public final class NamedPipeClient implements AutoCloseable {

    private static final int GENERIC_READ = 0x80000000;
    private static final int GENERIC_WRITE = 0x40000000;
    private static final int OPEN_EXISTING = 3;
    private static final int ERROR_FILE_NOT_FOUND = 2;
    private static final int ERROR_PIPE_BUSY = 231;
    private static final Pointer INVALID_HANDLE_VALUE = Pointer.createConstant(-1L);

    private final NamedPipeApi api = NamedPipeApi.INSTANCE;
    private final String pipeName;
    private Pointer handle;

    private NamedPipeClient(Pointer handle, String pipeName) {
        this.handle = handle;
        this.pipeName = pipeName;
    }

    public static NamedPipeClient connect(String pipeName, int timeoutMillis) throws IOException {
        WString name = new WString(pipeName);
        long deadline = System.currentTimeMillis() + Math.max(0, timeoutMillis);
        while (true) {
            Pointer handle = NamedPipeApi.INSTANCE.CreateFileW(name,
                    GENERIC_READ | GENERIC_WRITE, 0, null, OPEN_EXISTING, 0, null);
            if (handle != null && !INVALID_HANDLE_VALUE.equals(handle)) {
                return new NamedPipeClient(handle, pipeName);
            }
            int error = Native.getLastError();
            long remaining = deadline - System.currentTimeMillis();
            if ((error == ERROR_FILE_NOT_FOUND || error == ERROR_PIPE_BUSY) && remaining > 0) {
                if (error == ERROR_PIPE_BUSY) {
                    NamedPipeApi.INSTANCE.WaitNamedPipeW(name,
                            (int) Math.min(remaining, 500));
                } else {
                    try {
                        Thread.sleep(50);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IOException("连接 IPC 管道被中断：" + pipeName);
                    }
                }
                continue;
            }
            throw new IOException("连接 IPC 管道失败：" + pipeName + "（错误码 " + error + "）");
        }
    }

    public byte[] request(byte[] payload, int maxResponseBytes) throws IOException {
        if (handle == null) {
            throw new IOException("IPC 连接已关闭：" + pipeName);
        }
        if (payload == null || payload.length == 0) {
            throw new IOException("IPC 请求体不能为空");
        }
        writeFrame(payload);
        return readFrame(maxResponseBytes);
    }

    public byte[] request(byte[] payload) throws IOException {
        return request(payload, 64 * 1024 * 1024);
    }

    private void writeFrame(byte[] payload) throws IOException {
        long length = payload.length;
        byte[] header = new byte[]{
                (byte) (length & 0xFF),
                (byte) ((length >> 8) & 0xFF),
                (byte) ((length >> 16) & 0xFF),
                (byte) ((length >> 24) & 0xFF)
        };
        writeAll(header);
        writeAll(payload);
    }

    private byte[] readFrame(int maxResponseBytes) throws IOException {
        byte[] header = new byte[4];
        readInto(header, 0, header.length, true);
        int length = (header[0] & 0xFF)
                | ((header[1] & 0xFF) << 8)
                | ((header[2] & 0xFF) << 16)
                | ((header[3] & 0xFF) << 24);
        if (length <= 0 || length > maxResponseBytes) {
            throw new IOException("IPC 响应帧长度非法：" + length);
        }
        byte[] payload = new byte[length];
        readInto(payload, 0, payload.length, false);
        return payload;
    }

    private void readInto(byte[] target, int offset, int length, boolean allowEofAtStart)
            throws IOException {
        int total = 0;
        IntByReference read = new IntByReference();
        while (total < length) {
            int chunkLength = Math.min(64 * 1024, length - total);
            byte[] chunk = new byte[chunkLength];
            read.setValue(0);
            if (!api.ReadFile(handle, chunk, chunkLength, read, null)) {
                int error = Native.getLastError();
                if (allowEofAtStart && total == 0) {
                    throw new EOFException("IPC 服务端关闭了连接");
                }
                throw new IOException("IPC ReadFile 失败（错误码 " + error + "）");
            }
            int count = read.getValue();
            if (count <= 0) {
                if (allowEofAtStart && total == 0) {
                    throw new EOFException("IPC 服务端关闭了连接");
                }
                throw new EOFException("IPC 响应帧不完整");
            }
            System.arraycopy(chunk, 0, target, offset + total, count);
            total += count;
        }
    }

    private void writeAll(byte[] data) throws IOException {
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

    @Override
    public void close() {
        if (handle != null) {
            try {
                api.CloseHandle(handle);
            } finally {
                handle = null;
            }
        }
    }
}
