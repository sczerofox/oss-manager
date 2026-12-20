package org.lazy.oss.service.impl;

import org.lazy.oss.config.BaseUrlProvider;
import org.lazy.oss.data.vo.SystemStatusVO;
import org.lazy.oss.data.vo.UserVO;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.entity.UserEntity;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.repository.ConfigRepository;
import org.lazy.oss.io.repository.UserRepository;
import org.lazy.oss.service.DataRootService;
import org.lazy.oss.service.SystemService;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** 服务状态汇总：把数据根、目录、JSON 文件、配置与账号拼成一个 VO。 */
@Service
public class SystemServiceImpl implements SystemService {

    private final DataRootPaths paths;
    private final DataRootService dataRootService;
    private final ConfigRepository configRepository;
    private final UserRepository userRepository;
    private final BaseUrlProvider urls;

    public SystemServiceImpl(DataRootPaths paths, DataRootService dataRootService,
                             ConfigRepository configRepository, UserRepository userRepository,
                             BaseUrlProvider urls) {
        this.paths = paths;
        this.dataRootService = dataRootService;
        this.configRepository = configRepository;
        this.userRepository = userRepository;
        this.urls = urls;
    }

    @Override
    public SystemStatusVO status() {
        Map<String, Boolean> directories = new LinkedHashMap<>();
        for (String name : DataRootPaths.DIRECTORIES) {
            directories.put(name, Files.isDirectory(paths.root().resolve(name)));
        }

        Map<String, SystemStatusVO.FileInfo> files = new LinkedHashMap<>();
        for (Path file : new Path[]{paths.configFile(), paths.serverFile(), paths.userFile(),
                paths.fileIndexFile(), paths.shareIndexFile(), paths.trashIndexFile(),
                paths.bigFileIndexFile()}) {
            files.put(relative(file), fileInfo(file));
        }

        ConfigEntity config = configRepository.load();
        UserEntity user = userRepository.load();
        UserVO userVO = user.hasAccount()
                ? new UserVO(user.username(), user.userId(), user.currentBucket(), user.currentProject(),
                        user.createdAt(), user.updatedAt(), user.lastLoginAt(), true, user.avatarOrEmpty())
                : null;

        return new SystemStatusVO(urls.host(), urls.port(), urls.baseUrl(),
                paths.root().toString(), dataRootService.isReady(),
                directories, files, config, userVO);
    }

    private SystemStatusVO.FileInfo fileInfo(Path file) {
        if (!Files.exists(file)) {
            return new SystemStatusVO.FileInfo(false, null, null);
        }
        try {
            return new SystemStatusVO.FileInfo(true, Files.size(file),
                    Instant.ofEpochMilli(Files.getLastModifiedTime(file).toMillis()).toString());
        } catch (IOException e) {
            return new SystemStatusVO.FileInfo(true, -1L, "");
        }
    }

    private String relative(Path file) {
        return paths.root().relativize(file).toString().replace('\\', '/');
    }
}
