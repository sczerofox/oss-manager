package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.data.vo.ServerConfigVO;
import org.lazy.oss.entity.ServerEntity;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.repository.ServerConfigRepository;
import org.lazy.oss.service.ServerConfigService;
import org.lazy.oss.util.HostUtils;
import org.springframework.stereotype.Service;

/** data/oss.db 的 server_config 表 读写；监听器实际使用的值在启动时读取，因此修改只标记待重启。 */
@Service
public class ServerConfigServiceImpl implements ServerConfigService {

    private final ServerConfigRepository repository;
    private volatile ServerEntity running;

    public ServerConfigServiceImpl(ServerConfigRepository repository) {
        this.repository = repository;
    }

    /** 启动后首次访问时读取运行中配置（避免数据根初始化前就打开数据库）。 */
    private ServerEntity running() {
        ServerEntity current = running;
        if (current == null) {
            synchronized (this) {
                if (running == null) {
                    running = repository.load();
                }
                current = running;
            }
        }
        return current;
    }

    @Override
    public ServerConfigVO get() {
        ServerEntity current = repository.load();
        return view(current);
    }

    @Override
    public ServerConfigVO update(Boolean enabled, String host, Integer port) {
        if (enabled == null && host == null && port == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "enabled、host、port 至少提供一个");
        }
        ServerEntity current = repository.load();
        boolean nextEnabled = enabled == null ? current.enabled() : enabled;
        String nextHost = HostUtils.validateHost(host == null ? current.host() : host);
        int nextPort = current.port();
        if (port != null) {
            if (port < 1 || port > 65535) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT,
                        "server_port 必须在 1-65535 之间：" + port);
            }
            nextPort = port;
        }
        ServerEntity updated = new ServerEntity(1, nextEnabled, nextHost, nextPort);
        if (!updated.equals(current)) {
            repository.save(updated);
        }
        return view(updated);
    }

    private ServerConfigVO view(ServerEntity current) {
        return new ServerConfigVO(current.enabled(), current.host(), current.port(),
                !current.equals(running()));
    }
}
