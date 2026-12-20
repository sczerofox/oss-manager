package org.lazy.oss.io.repository;

import org.lazy.oss.entity.ServerEntity;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.JsonStorage;
import org.springframework.stereotype.Repository;

import java.nio.file.Files;

/** config/server.json 的读写。 */
@Repository
public class ServerConfigRepository {

    private final JsonStorage storage;
    private final DataRootPaths paths;

    public ServerConfigRepository(JsonStorage storage, DataRootPaths paths) {
        this.storage = storage;
        this.paths = paths;
    }

    public ServerEntity load() {
        if (!Files.exists(paths.serverFile())) {
            return ServerEntity.defaults();
        }
        return storage.read(paths.serverFile(), ServerEntity.class).normalized();
    }

    public void save(ServerEntity server) {
        storage.write(paths.serverFile(), server.normalized());
    }

    public boolean exists() {
        return Files.exists(paths.serverFile());
    }
}
