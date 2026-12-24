package org.lazy.oss.io.repository;

import org.lazy.oss.entity.ConfigEntity;
import org.lazy.oss.io.SqliteDatabase;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;

/** 运行配置 config（SQLite data/oss.db 的 config 单行表）。 */
@Repository
public class ConfigRepository {

    private final SqliteDatabase database;

    public ConfigRepository(SqliteDatabase database) {
        this.database = database;
    }

    public ConfigEntity load() {
        return database.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT version, current_user, current_bucket, current_project, max_upload_size, "
                            + "max_large_upload_size, upload_chunk_size, upload_session_ttl_seconds, "
                            + "upload_max_active_per_user, size_unit, language, token_ttl_seconds "
                            + "FROM config WHERE id = 1");
                 ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return ConfigEntity.defaults();
                }
                return new ConfigEntity(
                        rs.getInt("version"),
                        rs.getString("current_user"),
                        rs.getString("current_bucket"),
                        rs.getString("current_project"),
                        rs.getLong("max_upload_size"),
                        rs.getLong("max_large_upload_size"),
                        rs.getLong("upload_chunk_size"),
                        rs.getLong("upload_session_ttl_seconds"),
                        rs.getInt("upload_max_active_per_user"),
                        rs.getString("size_unit"),
                        rs.getString("language"),
                        rs.getLong("token_ttl_seconds")).normalized();
            }
        });
    }

    public void save(ConfigEntity config) {
        ConfigEntity value = config.normalized();
        database.write(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR REPLACE INTO config (id, version, current_user, current_bucket, current_project, "
                            + "max_upload_size, max_large_upload_size, upload_chunk_size, upload_session_ttl_seconds, "
                            + "upload_max_active_per_user, size_unit, language, token_ttl_seconds) "
                            + "VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setInt(1, value.version());
                ps.setString(2, value.currentUser());
                ps.setString(3, value.currentBucket());
                ps.setString(4, value.currentProject());
                ps.setLong(5, value.maxUploadSize());
                ps.setLong(6, value.maxLargeUploadSize());
                ps.setLong(7, value.uploadChunkSize());
                ps.setLong(8, value.uploadSessionTtlSeconds());
                ps.setInt(9, value.uploadMaxActivePerUser());
                ps.setString(10, value.sizeUnit());
                ps.setString(11, value.language());
                ps.setLong(12, value.tokenTtlSeconds());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public boolean exists() {
        return database.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM config WHERE id = 1");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        });
    }
}
