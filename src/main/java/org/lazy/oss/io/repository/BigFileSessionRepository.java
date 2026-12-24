package org.lazy.oss.io.repository;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.entity.BigFileSession;
import org.lazy.oss.exception.BizException;
import org.lazy.oss.io.SqliteDatabase;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 大文件上传会话（SQLite big_file_sessions 表）；分片文件仍在 temp/big-file/&lt;upload_id&gt;/chunks/。
 */
@Repository
public class BigFileSessionRepository {

    private static final Pattern UPLOAD_ID = Pattern.compile("big-[0-9a-f]{32}");

    private final SqliteDatabase database;

    public BigFileSessionRepository(SqliteDatabase database) {
        this.database = database;
    }

    public BigFileSession load(String uploadId) {
        if (uploadId == null || !UPLOAD_ID.matcher(uploadId).matches()) {
            throw new BizException(ErrorCode.UPLOAD_NOT_FOUND, "上传会话不存在：" + uploadId);
        }
        return database.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT version, upload_id, file_name, size, chunk_size, total_chunks, md5, "
                            + "bucket, project, created_at, expires_at FROM big_file_sessions WHERE upload_id = ?")) {
                ps.setString(1, uploadId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new BizException(ErrorCode.UPLOAD_NOT_FOUND, "上传会话不存在：" + uploadId);
                    }
                    return read(rs);
                }
            }
        });
    }

    public void save(BigFileSession session) {
        database.write(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT OR REPLACE INTO big_file_sessions (upload_id, version, file_name, size, chunk_size, "
                            + "total_chunks, md5, bucket, project, created_at, expires_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, session.uploadId());
                ps.setInt(2, session.version());
                ps.setString(3, session.fileName());
                ps.setLong(4, session.size());
                ps.setLong(5, session.chunkSize());
                ps.setInt(6, session.totalChunks());
                ps.setString(7, session.md5() == null ? "" : session.md5());
                ps.setString(8, session.bucket());
                ps.setString(9, session.project());
                ps.setString(10, session.createdAt());
                ps.setString(11, session.expiresAt());
                ps.executeUpdate();
            }
            return null;
        });
    }

    public void delete(String uploadId) {
        database.write(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "DELETE FROM big_file_sessions WHERE upload_id = ?")) {
                ps.setString(1, uploadId);
                ps.executeUpdate();
            }
            return null;
        });
    }

    /** 全部会话：按创建时间倒序（created_at 为空排最后）。 */
    public List<BigFileSession> list() {
        return database.read(conn -> {
            List<BigFileSession> sessions = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT version, upload_id, file_name, size, chunk_size, total_chunks, md5, "
                            + "bucket, project, created_at, expires_at FROM big_file_sessions "
                            + "ORDER BY created_at DESC");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    sessions.add(read(rs));
                }
            }
            return sessions;
        });
    }

    public int count() {
        return database.read(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM big_file_sessions");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        });
    }

    private static BigFileSession read(ResultSet rs) throws java.sql.SQLException {
        return new BigFileSession(
                rs.getInt("version"),
                rs.getString("upload_id"),
                rs.getString("file_name"),
                rs.getLong("size"),
                rs.getLong("chunk_size"),
                rs.getInt("total_chunks"),
                rs.getString("md5") == null ? "" : rs.getString("md5"),
                rs.getString("bucket"),
                rs.getString("project"),
                rs.getString("created_at"),
                rs.getString("expires_at"));
    }
}
