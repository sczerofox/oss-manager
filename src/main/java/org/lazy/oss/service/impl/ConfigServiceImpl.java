package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.data.dto.UpdateConfigRequest;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.entity.UserEntity;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.repository.ConfigRepository;
import org.lazy.oss.io.repository.UserRepository;
import org.lazy.oss.service.ConfigService;
import org.lazy.oss.util.SizeUtils;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

import java.util.Locale;
import java.util.Set;

/** config.json 的读写与「当前上下文」维护。 */
@Service
public class ConfigServiceImpl implements ConfigService {

    private final ConfigRepository configRepository;
    private final UserRepository userRepository;

    public ConfigServiceImpl(ConfigRepository configRepository, UserRepository userRepository) {
        this.configRepository = configRepository;
        this.userRepository = userRepository;
    }

    @Override
    public ConfigEntity get() {
        return configRepository.load();
    }

    /** 切换当前 Bucket / Project（调用方负责校验目录存在）。 */
    @Override
    public ConfigEntity updateCurrent(String bucket, String project) {
        ConfigEntity config = get();
        ConfigEntity updated = config.withCurrent(config.currentUser(),
                bucket == null ? config.currentBucket() : bucket,
                project == null ? config.currentProject() : project);
        save(updated);
        return updated;
    }

    @Override
    public ConfigEntity updateTokenTtl(long seconds) {
        if (seconds <= 0) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "令牌有效期必须大于 0 秒");
        }
        ConfigEntity updated = get().withTokenTtl(seconds);
        save(updated);
        return updated;
    }

    @Override
    public ConfigEntity updateMaxUploadSize(long bytes) {
        SizeUtils.validateUploadSize(bytes);
        ConfigEntity updated = get().withMaxUploadSize(bytes);
        save(updated);
        return updated;
    }

    /**
     * 通用部分更新 config.json：先完整校验所有提供的字段，全部合法才落盘（原子语义）。
     * bucket/project 由控制层校验并规范化，null 表示不变，project="" 表示清空当前项目。
     */
    @Override
    public ConfigEntity update(UpdateConfigRequest request, String bucket, String project) {
        if (request == null) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT, "请求体不能为空");
        }
        ConfigEntity current = get();
        boolean any = false;

        Long maxUploadSize = null;
        if (request.maxUploadSize() != null) {
            maxUploadSize = parseSize(request.maxUploadSize(), "max_upload_size", SizeUtils.MAX_UPLOAD_SIZE);
            any = true;
        }
        Long maxLargeUploadSize = null;
        if (request.maxLargeUploadSize() != null) {
            maxLargeUploadSize = parseSize(request.maxLargeUploadSize(), "max_large_upload_size",
                    SizeUtils.MAX_UPLOAD_SIZE);
            any = true;
        }
        Long uploadChunkSize = null;
        if (request.uploadChunkSize() != null) {
            uploadChunkSize = parseSize(request.uploadChunkSize(), "upload_chunk_size",
                    ConfigEntity.MAX_UPLOAD_CHUNK_SIZE);
            any = true;
        }
        Long uploadSessionTtl = null;
        if (request.uploadSessionTtlSeconds() != null) {
            if (request.uploadSessionTtlSeconds() <= 0) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT,
                        "upload_session_ttl_seconds 必须大于 0");
            }
            uploadSessionTtl = request.uploadSessionTtlSeconds();
            any = true;
        }
        Integer uploadMaxActive = null;
        if (request.uploadMaxActivePerUser() != null) {
            if (request.uploadMaxActivePerUser() <= 0) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT,
                        "upload_max_active_per_user 必须大于 0");
            }
            uploadMaxActive = request.uploadMaxActivePerUser();
            any = true;
        }
        String sizeUnit = null;
        if (request.sizeUnit() != null) {
            String normalized = request.sizeUnit().trim().toUpperCase(Locale.ROOT);
            if (!SIZE_UNITS.contains(normalized)) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT,
                        "size_unit 仅支持 B、KB、MB、GB");
            }
            sizeUnit = normalized;
            any = true;
        }
        String language = null;
        if (request.language() != null) {
            String normalized = request.language().trim();
            if (!normalized.matches("[A-Za-z0-9_-]{1,32}")) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT,
                        "language 只能包含字母、数字、下划线、连字符且长度 1～32");
            }
            language = normalized;
            any = true;
        }
        Long tokenTtl = null;
        if (request.tokenTtlSeconds() != null) {
            if (request.tokenTtlSeconds() <= 0) {
                throw new BizException(ErrorCode.INVALID_ARGUMENT, "token_ttl_seconds 必须大于 0");
            }
            tokenTtl = request.tokenTtlSeconds();
            any = true;
        }
        if (bucket != null) {
            any = true;
        }
        if (project != null) {
            any = true;
        }
        if (!any) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    "没有可修改的配置字段（version、current_user 为只读，不能通过本接口修改）");
        }

        ConfigEntity updated = new ConfigEntity(
                current.version(),
                current.currentUser(),
                bucket != null ? bucket : current.currentBucket(),
                project != null ? project : current.currentProject(),
                maxUploadSize != null ? maxUploadSize : current.maxUploadSize(),
                maxLargeUploadSize != null ? maxLargeUploadSize : current.maxLargeUploadSize(),
                uploadChunkSize != null ? uploadChunkSize : current.uploadChunkSize(),
                uploadSessionTtl != null ? uploadSessionTtl : current.uploadSessionTtlSeconds(),
                uploadMaxActive != null ? uploadMaxActive : current.uploadMaxActivePerUser(),
                sizeUnit != null ? sizeUnit : current.sizeUnit(),
                language != null ? language : current.language(),
                tokenTtl != null ? tokenTtl : current.tokenTtlSeconds());
        save(updated);
        return updated;
    }

    private static long parseSize(JsonNode value, String field, long maxBytes) {
        long bytes;
        try {
            bytes = SizeUtils.parseUploadSize(value);
        } catch (BizException e) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    field + " 必须是整数字节或 KB/MB/GB 字符串，范围 1024～" + maxBytes + " 字节");
        }
        if (bytes > maxBytes) {
            throw new BizException(ErrorCode.INVALID_ARGUMENT,
                    field + " 不能超过 " + maxBytes + " 字节");
        }
        return bytes;
    }

    private static final Set<String> SIZE_UNITS = Set.of("B", "KB", "MB", "GB");

    @Override
    public void save(ConfigEntity config) {
        configRepository.save(config);
        syncUserSnapshot(config);
    }

    /**
     * user.json 里的 current_bucket / current_project 只是快照（运行时权威是 config.json），
     * 值没变就不写盘。
     */
    @Override
    public void syncUserSnapshot(ConfigEntity config) {
        UserEntity user = userRepository.load();
        if (!user.hasAccount()) {
            return;
        }
        if (!equalsSafe(user.currentBucket(), config.currentBucket())
                || !equalsSafe(user.currentProject(), config.currentProject())) {
            userRepository.save(user.withCurrent(config.currentBucket(), config.currentProject()));
        }
    }

    private static boolean equalsSafe(String left, String right) {
        return left == null ? right == null : left.equals(right);
    }
}
