package org.lazy.oss.io.repository;

import org.lazy.oss.entity.BigFileIndex;
import org.lazy.oss.io.SqliteDatabase;
import org.springframework.stereotype.Repository;

/** 已完成大文件索引（SQLite big_files 表 + id_counters['big_file']）。 */
@Repository
public class BigFileRepository {

    private final SqliteDatabase database;

    public BigFileRepository(SqliteDatabase database) {
        this.database = database;
    }

    public BigFileIndex load() {
        return database.read(conn -> new BigFileIndex(1,
                FileIndexRows.lastId(conn, "big_file"),
                FileIndexRows.selectAll(conn, "big_files")));
    }

    public void save(BigFileIndex index) {
        BigFileIndex value = index.normalized();
        database.write(conn -> {
            FileIndexRows.save(conn, "big_files", "big_file", value.files(), value.lastId());
            return null;
        });
    }
}
