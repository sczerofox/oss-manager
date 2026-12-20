package org.lazy.oss.io.repository;

import org.lazy.oss.entity.FileIndex;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.JsonStorage;
import org.springframework.stereotype.Repository;

import java.nio.file.Files;

/** data/file.json 的读写。 */
@Repository
public class FileIndexRepository {

    private final JsonStorage storage;
    private final DataRootPaths paths;

    public FileIndexRepository(JsonStorage storage, DataRootPaths paths) {
        this.storage = storage;
        this.paths = paths;
    }

    public FileIndex load() {
        if (!Files.exists(paths.fileIndexFile())) {
            return FileIndex.empty();
        }
        return storage.read(paths.fileIndexFile(), FileIndex.class).normalized();
    }

    public void save(FileIndex index) {
        storage.write(paths.fileIndexFile(), index.normalized());
    }

    public boolean exists() {
        return Files.exists(paths.fileIndexFile());
    }
}
