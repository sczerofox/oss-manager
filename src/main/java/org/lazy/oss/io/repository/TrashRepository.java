package org.lazy.oss.io.repository;

import org.lazy.oss.entity.TrashIndex;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.JsonStorage;
import org.springframework.stereotype.Repository;

import java.nio.file.Files;

/** data/trash.json 的读写（桶 / 项目 / 文件三种条目的唯一权威）。 */
@Repository
public class TrashRepository {

    private final JsonStorage storage;
    private final DataRootPaths paths;

    public TrashRepository(JsonStorage storage, DataRootPaths paths) {
        this.storage = storage;
        this.paths = paths;
    }

    public TrashIndex load() {
        if (!Files.exists(paths.trashIndexFile())) {
            return TrashIndex.empty();
        }
        return storage.read(paths.trashIndexFile(), TrashIndex.class).normalized();
    }

    public void save(TrashIndex index) {
        storage.write(paths.trashIndexFile(), index.normalized());
    }

    public boolean exists() {
        return Files.exists(paths.trashIndexFile());
    }
}
