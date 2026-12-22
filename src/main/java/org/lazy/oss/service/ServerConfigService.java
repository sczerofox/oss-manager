package org.lazy.oss.service;

import org.lazy.oss.data.vo.ServerConfigVO;

/** config/server.json 的读取与更新。 */
public interface ServerConfigService {

    ServerConfigVO get();

    ServerConfigVO update(Boolean enabled, String host, Integer port,
                          String ipAddress, String baseUrl);
}
