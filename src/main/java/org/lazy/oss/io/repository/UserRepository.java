package org.lazy.oss.io.repository;

import org.lazy.oss.entity.UserEntity;
import org.lazy.oss.io.DataRootPaths;
import org.lazy.oss.io.JsonStorage;
import org.springframework.stereotype.Repository;

import java.nio.file.Files;

/** data/user.json 的读写（一个数据根只有一个账号）。 */
@Repository
public class UserRepository {

    private final JsonStorage storage;
    private final DataRootPaths paths;

    public UserRepository(JsonStorage storage, DataRootPaths paths) {
        this.storage = storage;
        this.paths = paths;
    }

    public UserEntity load() {
        if (!Files.exists(paths.userFile())) {
            return UserEntity.empty();
        }
        return storage.read(paths.userFile(), UserEntity.class);
    }

    public void save(UserEntity user) {
        storage.write(paths.userFile(), user);
    }

    public boolean exists() {
        return Files.exists(paths.userFile());
    }
}
