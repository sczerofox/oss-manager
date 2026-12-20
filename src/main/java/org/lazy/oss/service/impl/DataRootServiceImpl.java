package org.lazy.oss.service.impl;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.common.log.Log;
import org.lazy.oss.data.vo.InitReportVO;
import org.lazy.oss.entity.BigFileIndex;
import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.entity.FileIndex;
import org.lazy.oss.entity.ServerEntity;
import org.lazy.oss.entity.ShareIndex;
import org.lazy.oss.entity.TrashIndex;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.JsonStorage;
import org.lazy.oss.io.repository.BigFileRepository;
import org.lazy.oss.io.repository.ConfigRepository;
import org.lazy.oss.io.repository.FileIndexRepository;
import org.lazy.oss.io.repository.ServerConfigRepository;
import org.lazy.oss.io.repository.ShareRepository;
import org.lazy.oss.io.repository.TrashRepository;
import org.lazy.oss.io.repository.UserRepository;
import org.lazy.oss.service.DataRootService;
import org.slf4j.Logger;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 数据根初始化（FMT 开发文档第 91～94 节）：
 * 只补缺失、已存在不动、绝不覆盖业务数据；重复执行必须幂等。
 * 不创建默认账号、Bucket 或 Project。
 */
@Service
public class DataRootServiceImpl implements DataRootService {

    private static final Logger log = Log.get(DataRootServiceImpl.class);

    private final DataRootPaths paths;
    private final JsonStorage storage;
    private final ConfigRepository configRepository;
    private final ServerConfigRepository serverConfigRepository;
    private final UserRepository userRepository;
    private final FileIndexRepository fileIndexRepository;
    private final ShareRepository shareRepository;
    private final TrashRepository trashRepository;
    private final BigFileRepository bigFileRepository;

    private volatile boolean ready;

    public DataRootServiceImpl(DataRootPaths paths, JsonStorage storage,
                               ConfigRepository configRepository,
                               ServerConfigRepository serverConfigRepository,
                               UserRepository userRepository,
                               FileIndexRepository fileIndexRepository,
                               ShareRepository shareRepository,
                               TrashRepository trashRepository,
                               BigFileRepository bigFileRepository) {
        this.paths = paths;
        this.storage = storage;
        this.configRepository = configRepository;
        this.serverConfigRepository = serverConfigRepository;
        this.userRepository = userRepository;
        this.fileIndexRepository = fileIndexRepository;
        this.shareRepository = shareRepository;
        this.trashRepository = trashRepository;
        this.bigFileRepository = bigFileRepository;
    }

    @Override
    public synchronized InitReportVO initialize() {
        List<String> directories = new ArrayList<>();
        List<String> files = new ArrayList<>();
        ensureDirectories(directories);
        ensureLogFiles(files);
        ensureDefaultFiles(files);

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

    /** log/ 下固定两个文件：oss.log（全部日志）与 error.log（只收 ERROR）。 */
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

    /** 七个默认 JSON：缺则补；已有的读一遍（解析 + 版本检查），读不出来只报告、绝不重置。 */
    private void ensureDefaultFiles(List<String> created) {
        if (!Files.exists(paths.configFile())) {
            storage.write(paths.configFile(), ConfigEntity.defaults());
            created.add(relative(paths.configFile()));
        } else {
            configRepository.load();
        }

        if (!Files.exists(paths.serverFile())) {
            storage.write(paths.serverFile(), ServerEntity.defaults());
            created.add(relative(paths.serverFile()));
        } else {
            serverConfigRepository.load();
        }

        if (!Files.exists(paths.userFile())) {
            storage.writeTree(paths.userFile(), storage.mapper().createObjectNode().put("version", 1));
            created.add(relative(paths.userFile()));
        } else {
            userRepository.load();
        }

        if (!Files.exists(paths.fileIndexFile())) {
            fileIndexRepository.save(FileIndex.empty());
            created.add(relative(paths.fileIndexFile()));
        } else {
            FileIndex index = fileIndexRepository.load();
            if (!storage.readTree(paths.fileIndexFile()).has("last_id")) {
                // 旧版本 file.json 没有 last_id：只补字段，不动任何记录
                fileIndexRepository.save(index);
                log.info("补齐 file.json 的 last_id 字段：{}", relative(paths.fileIndexFile()));
            }
        }

        if (!Files.exists(paths.shareIndexFile())) {
            shareRepository.save(ShareIndex.empty());
            created.add(relative(paths.shareIndexFile()));
        } else {
            ShareIndex index = shareRepository.load();
            if (!storage.readTree(paths.shareIndexFile()).has("last_id")) {
                shareRepository.save(index);
                log.info("补齐 share.json 的 last_id 字段：{}", relative(paths.shareIndexFile()));
            }
        }

        if (!Files.exists(paths.trashIndexFile())) {
            trashRepository.save(TrashIndex.empty());
            created.add(relative(paths.trashIndexFile()));
        } else {
            TrashIndex index = trashRepository.load();
            if (!storage.readTree(paths.trashIndexFile()).has("last_id")) {
                trashRepository.save(index);
                log.info("补齐 trash.json 的 last_id 字段：{}", relative(paths.trashIndexFile()));
            }
        }

        if (!Files.exists(paths.bigFileIndexFile())) {
            bigFileRepository.save(BigFileIndex.empty());
            created.add(relative(paths.bigFileIndexFile()));
        } else {
            BigFileIndex index = bigFileRepository.load();
            boolean legacy = !storage.readTree(paths.bigFileIndexFile()).has("files");
            if (legacy) {
                // 旧格式的 last_id 是上传会话 ID，不能继续当作已完成大文件 ID 使用。
                String lastId = index.files().isEmpty()
                        ? ""
                        : index.files().get(index.files().size() - 1).fileId();
                index = new BigFileIndex(index.version(), lastId, index.files());
            }
            if (legacy || !storage.readTree(paths.bigFileIndexFile()).has("last_id")) {
                bigFileRepository.save(index);
                log.info("规范化 big-file.json（补齐 last_id/files，旧 sessions 字段不再使用）：{}",
                        relative(paths.bigFileIndexFile()));
            }
        }
    }

    private String relative(Path file) {
        return paths.root().relativize(file).toString().replace('\\', '/');
    }
}
