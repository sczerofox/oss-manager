package org.lazy.oss.io.repository;

import org.lazy.oss.entity.ShareIndex;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.JsonStorage;
import org.springframework.stereotype.Repository;

import java.nio.file.Files;

/** data/share.json 的读写。 */
@Repository
public class ShareRepository {

    private final JsonStorage storage;
    private final DataRootPaths paths;

    public ShareRepository(JsonStorage storage, DataRootPaths paths) {
        this.storage = storage;
        this.paths = paths;
    }

    public ShareIndex load() {
        if (!Files.exists(paths.shareIndexFile())) {
            return ShareIndex.empty();
        }
        return storage.read(paths.shareIndexFile(), ShareIndex.class).normalized();
    }

    public void save(ShareIndex index) {
        storage.write(paths.shareIndexFile(), index.normalized());
    }

    public boolean exists() {
        return Files.exists(paths.shareIndexFile());
    }
}
