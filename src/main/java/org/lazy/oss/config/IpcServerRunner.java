package org.lazy.oss.config;

import org.lazy.oss.common.log.Log;
import org.lazy.oss.ipc.NamedPipeServer;
import org.lazy.oss.service.IpcService;
import org.slf4j.Logger;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Locale;

/** 在数据根初始化之后启动 IPC 命名管道；IPC 失败会让应用启动失败，不静默降级。 */
@Component
@Order(100)
public class IpcServerRunner implements ApplicationRunner, DisposableBean {

    private static final Logger log = Log.get(IpcServerRunner.class);

    private final IpcProperties properties;
    private final IpcService ipcService;
    private NamedPipeServer server;

    public IpcServerRunner(IpcProperties properties, IpcService ipcService) {
        this.properties = properties;
        this.ipcService = ipcService;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.isEnabled()) {
            log.info("IPC 命名管道已关闭（oss.ipc.enabled=false）");
            return;
        }
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            log.warn("IPC 命名管道仅支持 Windows，当前系统：{}，已跳过", System.getProperty("os.name"));
            return;
        }
        NamedPipeServer next = new NamedPipeServer(properties.pipe(),
                properties.maxFrameBytes(), ipcService::handle);
        try {
            next.start();
        } catch (RuntimeException e) {
            log.error("启动 IPC 命名管道失败：{}", e.getMessage());
            throw e;
        }
        server = next;
    }

    @Override
    public void destroy() {
        if (server != null) {
            server.close();
        }
    }
}
