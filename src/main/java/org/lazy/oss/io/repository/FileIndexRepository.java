package org.lazy.oss.io.repository;

import org.lazy.oss.entity.FileIndex;
import org.lazy.oss.io.SqliteDatabase;
import org.springframework.stereotype.Repository;

/** 普通文件索引（SQLite files 表 + id_counters['file']）。 */
@Repository
public class FileIndexRepository {

    private final SqliteDatabase database;

    public FileIndexRepository(SqliteDatabase database) {
        this.database = database;
    }

    public FileIndex load() {
        return database.read(conn -> new FileIndex(1,
                FileIndexRows.lastId(conn, "file"),
                FileIndexRows.selectAll(conn, "files")));
    }

    public void save(FileIndex index) {
        FileIndex value = index.normalized();
        database.write(conn -> {
            FileIndexRows.save(conn, "files", "file", value.files(), value.lastId());
            return null;
        });
    }
}
