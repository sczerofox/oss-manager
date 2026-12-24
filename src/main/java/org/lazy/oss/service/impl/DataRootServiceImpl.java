package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.common.log.Log;
import org.lazy.oss.data.vo.InitReportVO;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.entity.ServerEntity;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.SqliteDatabase;
import org.lazy.oss.io.repository.ConfigRepository;
import org.lazy.oss.io.repository.ServerConfigRepository;
import org.lazy.oss.service.DataRootService;
import org.lazy.oss.util.NetworkUtils;
import org.slf4j.Logger;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 数据根初始化（v2：无 config/ 目录，配置与数据统一放在 data/oss.db）：
 * 只补缺失、已存在不动、绝不覆盖业务数据；重复执行必须幂等。
 * 不创建默认账号、Bucket 或 Project。
 */
@Service
public class DataRootServiceImpl implements DataRootService {

    private static final Logger log = Log.get(DataRootServiceImpl.class);

    private final DataRootPaths paths;
    private final SqliteDatabase database;
    private final ConfigRepository configRepository;
    private final ServerConfigRepository serverConfigRepository;

    private volatile boolean ready;

    public DataRootServiceImpl(DataRootPaths paths, SqliteDatabase database,
                               ConfigRepository configRepository,
                               ServerConfigRepository serverConfigRepository) {
        this.paths = paths;
        this.database = database;
        this.configRepository = configRepository;
        this.serverConfigRepository = serverConfigRepository;
    }

    @Override
    public synchronized InitReportVO initialize() {
        List<String> directories = new ArrayList<>();
        List<String> files = new ArrayList<>();
        ensureDirectories(directories);
        ensureLogFiles(files);

        boolean databaseCreated = database.initialize();
        if (databaseCreated) {
            files.add(relative(paths.databaseFile()));
        }
        if (!configRepository.exists()) {
            configRepository.save(ConfigEntity.defaults());
        }
        if (!serverConfigRepository.exists()) {
            // 首次初始化：自动探测本机局域网 IPv4 写入 server_config.host（探测不到回退 localhost）；
            // 已有记录不覆盖，之后可通过 PUT /api/config/server 或 sqlite 手工修改
            serverConfigRepository.save(ServerEntity.defaults(NetworkUtils.detectLanIpv4()));
        }

        ready = true;
        if (directories.isEmpty() && files.isEmpty()) {
            log.info("数据根完整：{}", paths.root());
        } else {
            if (!directories.isEmpty()) {
                log.info("数据根新建目录：{}", String.join(", ", directories));
            }
            if (!files.isEmpty()) {
                log.info("数据根新建文件：{}", String.join(", ", files));
            }
        }
        return new InitReportVO(paths.root().toString(), ready,
                List.copyOf(directories), List.copyOf(files),
                List.of(), List.of());
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    private void ensureDirectories(List<String> created) {
        for (String name : DataRootPaths.DIRECTORIES) {
            Path dir = paths.root().resolve(name);
            if (!Files.isDirectory(dir)) {
                try {
                    Files.createDirectories(dir);
                    created.add(name);
                } catch (IOException e) {
                    throw new BizException(ErrorCode.DIRECTORY_CREATE_FAILED,
                            "创建目录失败：" + dir + "，" + e.getMessage());
                }
            }
        }
    }

    /** log/ 下固定三个文件：oss.log（全部日志）、error.log（只收 ERROR）、web.log。 */
    private void ensureLogFiles(List<String> created) {
        for (String name : List.of("oss.log", "error.log", "web.log")) {
            Path file = paths.logDir().resolve(name);
            if (!Files.exists(file)) {
                try {
                    Files.createFile(file);
                    created.add(relative(file));
                } catch (IOException e) {
                    throw new BizException(ErrorCode.IO_ERROR, "创建日志文件失败：" + file + "，" + e.getMessage());
                }
            }
        }
    }

    private String relative(Path file) {
        return paths.root().relativize(file).toString().replace('\\', '/');
    }
}
