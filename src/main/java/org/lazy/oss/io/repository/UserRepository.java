package org.lazy.oss.io.repository;

import org.lazy.oss.entity.UserEntity;
import org.lazy.oss.io.SqliteDatabase;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;

/** 单账号数据（SQLite data/oss.db 的 user_account 单行表；无行表示还没有账号）。 */
@Repository
public class UserRepository {

    private final SqliteDatabase database;

    public UserRepository(SqliteDatabase database) {
        this.database = database;
    }

    public UserEntity load() {
        return database.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT version, user_id, username, password_hash, password_salt, token, "
                            + "token_issued_at, token_expires_at, current_bucket, current_project, "
                            + "created_at, updated_at, last_login_at, password_changed, avatar "
                            + "FROM user_account WHERE id = 1");
                 ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return UserEntity.empty();
                }
                return new UserEntity(
                        rs.getInt("version"),
                        rs.getString("user_id"),
                        rs.getString("username"),
                        rs.getString("password_hash"),
                        rs.getString("password_salt"),
                        rs.getString("token"),
                        rs.getString("token_issued_at"),
                        rs.getString("token_expires_at"),
                        rs.getString("current_bucket"),
                        rs.getString("current_project"),
                        rs.getString("created_at"),
                        rs.getString("updated_at"),
                        rs.getString("last_login_at"),
                        rs.getInt("password_changed") != 0,
                        rs.getString("avatar"));
            }
        });
    }

    public void save(UserEntity user) {
        database.write(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR REPLACE INTO user_account (id, version, user_id, username, password_hash, "
                            + "password_salt, token, token_issued_at, token_expires_at, current_bucket, "
                            + "current_project, created_at, updated_at, last_login_at, password_changed, avatar) "
                            + "VALUES (1, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setInt(1, user.version());
                ps.setString(2, user.userId());
                ps.setString(3, user.username());
                ps.setString(4, user.passwordHash());
                ps.setString(5, user.passwordSalt());
                ps.setString(6, user.token());
                ps.setString(7, user.tokenIssuedAt());
                ps.setString(8, user.tokenExpiresAt());
                ps.setString(9, user.currentBucket());
                ps.setString(10, user.currentProject());
                ps.setString(11, user.createdAt());
                ps.setString(12, user.updatedAt());
                ps.setString(13, user.lastLoginAt());
                ps.setInt(14, user.passwordChanged() ? 1 : 0);
                ps.setString(15, user.avatarOrEmpty());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public boolean exists() {
        return database.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM user_account WHERE id = 1");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        });
    }
}
