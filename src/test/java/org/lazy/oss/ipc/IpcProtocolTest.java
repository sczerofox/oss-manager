package org.lazy.oss.ipc;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 命名管道字节流与多帧处理的基础协议测试。 */
class IpcProtocolTest {

    @Test
    void servesMultipleFramesAndClients() throws Exception {
        String pipe = "\\\\.\\pipe\\oss-ipc-proto-" + UUID.randomUUID();
        byte[] first = "{\"id\":1,\"op\":\"first\"}".getBytes(StandardCharsets.UTF_8);
        byte[] second = "{\"id\":2,\"op\":\"second\"}".getBytes(StandardCharsets.UTF_8);

        try (NamedPipeServer server = new NamedPipeServer(pipe, 1024 * 1024, request -> request)) {
            server.start();
            try (NamedPipeClient client = NamedPipeClient.connect(pipe, 5000)) {
                assertArrayEquals(first, client.request(first));
                assertArrayEquals(second, client.request(second));
            }
            try (NamedPipeClient client = NamedPipeClient.connect(pipe, 5000)) {
                assertArrayEquals(first, client.request(first));
            }
        }
    }

    @Test
    void rejectsOversizedFrameAndKeepsServing() throws Exception {
        String pipe = "\\\\.\\pipe\\oss-ipc-proto-" + UUID.randomUUID();
        try (NamedPipeServer server = new NamedPipeServer(pipe, 1024, request -> request)) {
            server.start();
            try (NamedPipeClient client = NamedPipeClient.connect(pipe, 5000)) {
                byte[] response = client.request(new byte[1500], 4096);
                assertTrue(new String(response, StandardCharsets.UTF_8).contains("OSS-006"));
            }
            try (NamedPipeClient client = NamedPipeClient.connect(pipe, 5000)) {
                byte[] request = "{\"id\":2}".getBytes(StandardCharsets.UTF_8);
                assertArrayEquals(request, client.request(request));
            }
        }
    }

    @Test
    void rejectsSecondServerOnSamePipe() {
        String pipe = "\\\\.\\pipe\\oss-ipc-proto-" + UUID.randomUUID();
        try (NamedPipeServer first = new NamedPipeServer(pipe, 1024, request -> request)) {
            first.start();
            NamedPipeServer second = new NamedPipeServer(pipe, 1024, request -> request);
            assertThrows(IllegalStateException.class, second::start);
        }
    }
}
