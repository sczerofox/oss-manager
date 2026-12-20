package org.lazy.oss.data.vo;

import org.lazy.oss.entity.ConfigEntity;

import java.util.Map;

/** 服务与数据根状态。 */
public record SystemStatusVO(
        String host,
        int port,
        String baseUrl,
        String root,
        boolean ready,
        Map<String, Boolean> directories,
        Map<String, FileInfo> files,
        ConfigEntity config,
        UserVO user) {

    /** 数据根里一个 JSON 文件的状态。 */
    public record FileInfo(boolean exists, Long size, String modifiedAt) {
    }
}
