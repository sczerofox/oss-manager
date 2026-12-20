package org.lazy.oss.io.repository;

import org.lazy.oss.entity.BigFileIndex;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.JsonStorage;
import org.springframework.stereotype.Repository;

import java.nio.file.Files;

/** data/big-file.json 的读写。 */
@Repository
public class BigFileRepository {

    private final JsonStorage storage;
    private final DataRootPaths paths;

    public BigFileRepository(JsonStorage storage, DataRootPaths paths) {
        this.storage = storage;
        this.paths = paths;
    }

    public BigFileIndex load() {
        if (!Files.exists(paths.bigFileIndexFile())) {
            return BigFileIndex.empty();
        }
        return storage.read(paths.bigFileIndexFile(), BigFileIndex.class).normalized();
    }

    public void save(BigFileIndex index) {
        storage.write(paths.bigFileIndexFile(), index.normalized());
    }

    public boolean exists() {
        return Files.exists(paths.bigFileIndexFile());
    }
}
