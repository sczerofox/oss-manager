package org.lazy.oss.service;

import org.lazy.oss.data.dto.UpdateConfigRequest;
import org.lazy.oss.entity.ConfigEntity;

/** config.json 的读取与「当前上下文」维护。 */
public interface ConfigService {

    ConfigEntity get();

    ConfigEntity updateCurrent(String bucket, String project);

    ConfigEntity updateTokenTtl(long seconds);

    ConfigEntity updateMaxUploadSize(long bytes);

    /** 通用部分更新：bucket/project 为空表示不变（project="" 表示清空当前项目），其余字段同理。 */
    ConfigEntity update(UpdateConfigRequest request, String bucket, String project);

    void save(ConfigEntity config);

    void syncUserSnapshot(ConfigEntity config);
}
