package org.lazy.oss.io.repository;

import org.lazy.oss.entity.ServerEntity;
import org.lazy.oss.io.SqliteDatabase;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;

/** 监听配置 server_config（SQLite data/oss.db 的 server_config 单行表）。 */
@Repository
public class ServerConfigRepository {

    private final SqliteDatabase database;

    public ServerConfigRepository(SqliteDatabase database) {
        this.database = database;
    }

    public ServerEntity load() {
        return database.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT version, enabled, host, port FROM server_config WHERE id = 1");
                 ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return ServerEntity.defaults();
                }
                return new ServerEntity(rs.getInt("version"), rs.getInt("enabled") != 0,
                        rs.getString("host"), rs.getInt("port")).normalized();
            }
        });
    }

    public void save(ServerEntity server) {
        ServerEntity value = server.normalized();
        database.write(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR REPLACE INTO server_config (id, version, enabled, host, port) "
                            + "VALUES (1, ?, ?, ?, ?)")) {
                ps.setInt(1, value.version());
                ps.setInt(2, value.enabled() ? 1 : 0);
                ps.setString(3, value.host());
                ps.setInt(4, value.port());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public boolean exists() {
        return database.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM server_config WHERE id = 1");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        });
    }
}
