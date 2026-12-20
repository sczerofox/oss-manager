package org.lazy.oss.io.repository;

import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.JsonStorage;
import org.springframework.stereotype.Repository;

import java.nio.file.Files;

/** config/config.json 的读写。 */
@Repository
public class ConfigRepository {

    private final JsonStorage storage;
    private final DataRootPaths paths;

    public ConfigRepository(JsonStorage storage, DataRootPaths paths) {
        this.storage = storage;
        this.paths = paths;
    }

    public ConfigEntity load() {
        if (!Files.exists(paths.configFile())) {
            return ConfigEntity.defaults();
        }
        return storage.read(paths.configFile(), ConfigEntity.class).normalized();
    }

    public void save(ConfigEntity config) {
        storage.write(paths.configFile(), config.normalized());
    }

    public boolean exists() {
        return Files.exists(paths.configFile());
    }
}
