package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.data.vo.ServerConfigVO;
import org.lazy.oss.entity.ServerEntity;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.repository.ServerConfigRepository;
import org.lazy.oss.service.ServerConfigService;
import org.lazy.oss.util.BaseUrlUtils;
import org.lazy.oss.util.HostUtils;
import org.springframework.stereotype.Service;

/** config/server.json 读写；监听器实际使用的值在启动时读取，因此修改只标记待重启。 */
@Service
public class ServerConfigServiceImpl implements ServerConfigService {

    private final ServerConfigRepository repository;
    private final ServerEntity running;

    public ServerConfigServiceImpl(ServerConfigRepository repository) {
        this.repository = repository;
        ServerEntity loaded = repository.load();
        String derived = derivedBaseUrl(loaded);
        if (!derived.equals(loaded.baseUrl())) {
            loaded = new ServerEntity(loaded.version(), loaded.enabled(), loaded.host(),
                    loaded.port(), loaded.ipAddress(), derived);
            repository.save(loaded);
        }
        this.running = loaded;
    }

    private static String derivedBaseUrl(ServerEntity entity) {
        return BaseUrlUtils.deriveBaseUrl(entity.host(), entity.port(), entity.ipAddress());
    }

    @Override
    public ServerConfigVO get() {
        ServerEntity current = repository.load();
        return view(current);
    }

    @Override
    public ServerConfigVO update(Boolean enabled, String host, Integer port,
                                 String ipAddress, String baseUrl) {
        if (enabled == null && host == null && port == null && ipAddress == null) {
            if (baseUrl != null) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT,
                        "base_url 由 ip_address 和 port 自动生成，不支持直接修改，请修改 ip_address");
            }
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "enabled、host、port、ip_address 至少提供一个");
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
        String nextIpAddress = ipAddress == null ? current.ipAddress()
                : HostUtils.validateIpAddress(ipAddress);
        String nextBaseUrl = BaseUrlUtils.deriveBaseUrl(nextHost, nextPort, nextIpAddress);
        ServerEntity updated = new ServerEntity(1, nextEnabled, nextHost, nextPort,
                nextIpAddress, nextBaseUrl);
        if (!updated.equals(current)) {
            repository.save(updated);
        }
        return view(updated);
    }

    private ServerConfigVO view(ServerEntity current) {
        return new ServerConfigVO(current.enabled(), current.host(), current.port(),
                current.ipAddress(), current.baseUrl(), !current.equals(running));
    }
}
