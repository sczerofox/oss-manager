package org.lazy.oss.service;

import org.lazy.oss.data.vo.ServerConfigVO;

/** data/oss.db 的 server_config 表 的读取与更新。 */
public interface ServerConfigService {

    ServerConfigVO get();

    ServerConfigVO update(Boolean enabled, String host, Integer port);
}
