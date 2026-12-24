package org.lazy.oss.io.repository;

import org.lazy.oss.entity.ShareIndex;
import org.lazy.oss.entity.ShareRecord;
import org.lazy.oss.io.SqliteDatabase;
import org.springframework.stereotype.Repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 分享索引（SQLite share_records 表 + id_counters['share']）。 */
@Repository
public class ShareRepository {

    private static final String SELECT_COLUMNS =
            "seq, share_id, token, file_id, file_name, bucket, project, size, md5, extension, file_type, max_download_count, download_count, expire_time, is_valid, created_at, last_download_at";
    private static final String INSERT_COLUMNS =
            "seq, token, file_id, file_name, bucket, project, size, md5, extension, file_type, max_download_count, download_count, expire_time, is_valid, created_at, last_download_at, share_id";

    private final SqliteDatabase database;

    public ShareRepository(SqliteDatabase database) {
        this.database = database;
    }

    public ShareIndex load() {
        return database.read(conn -> {
            List<ShareRecord> shares = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT " + SELECT_COLUMNS + " FROM share_records ORDER BY seq");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    shares.add(read(rs));
                }
            }
            return new ShareIndex(1, CounterRows.lastId(conn, "share"), shares);
        });
    }

    public void save(ShareIndex index) {
        ShareIndex value = index.normalized();
        database.write(conn -> {
            sync(conn, value.shares());
            CounterRows.save(conn, "share", value.lastId());
            return null;
        });
    }

    private static void sync(Connection conn, List<ShareRecord> shares) throws SQLException {
        Map<String, ShareRecord> existing = new HashMap<>();
        Map<String, Integer> seqs = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT " + SELECT_COLUMNS + " FROM share_records");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String id = rs.getString("share_id");
                seqs.put(id, rs.getInt("seq"));
                existing.put(id, read(rs));
            }
        }
        Set<String> targetIds = new HashSet<>();
        for (ShareRecord record : shares) {
            targetIds.add(record.shareId());
        }
        try (PreparedStatement delete = conn.prepareStatement(
                "DELETE FROM share_records WHERE share_id = ?")) {
            for (String id : existing.keySet()) {
                if (!targetIds.contains(id)) {
                    delete.setString(1, id);
                    delete.addBatch();
                }
            }
            delete.executeBatch();
        }
        try (PreparedStatement insert = conn.prepareStatement(
                "INSERT INTO share_records (" + INSERT_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
             PreparedStatement update = conn.prepareStatement(
                     "UPDATE share_records SET seq = ?, token = ?, file_id = ?, file_name = ?, bucket = ?, "
                             + "project = ?, size = ?, md5 = ?, extension = ?, file_type = ?, "
                             + "max_download_count = ?, download_count = ?, expire_time = ?, is_valid = ?, "
                             + "created_at = ?, last_download_at = ? WHERE share_id = ?")) {
            for (int i = 0; i < shares.size(); i++) {
                ShareRecord record = shares.get(i);
                ShareRecord old = existing.get(record.shareId());
                Integer oldSeq = seqs.get(record.shareId());
                if (old != null && old.equals(record) && oldSeq != null && oldSeq == i) {
                    continue;
                }
                if (old == null) {
                    int p = 1;
                    insert.setInt(p++, i);
                    p = bind(insert, p, record);
                    insert.setString(p, record.shareId());
                    insert.addBatch();
                } else {
                    int p = 1;
                    update.setInt(p++, i);
                    p = bind(update, p, record);
                    update.setString(p, record.shareId());
                    update.addBatch();
                }
            }
            insert.executeBatch();
            update.executeBatch();
        }
    }

    private static int bind(PreparedStatement ps, int start, ShareRecord r) throws SQLException {
        int p = start;
        ps.setString(p++, r.token());
        ps.setString(p++, r.fileId());
        ps.setString(p++, r.fileName());
        ps.setString(p++, r.bucket());
        ps.setString(p++, r.project());
        ps.setLong(p++, r.size());
        ps.setString(p++, r.md5());
        ps.setString(p++, r.extension());
        ps.setString(p++, r.fileType());
        ps.setInt(p++, r.maxDownloadCount());
        ps.setInt(p++, r.downloadCount());
        ps.setString(p++, r.expireTime());
        ps.setInt(p++, r.isValid() ? 1 : 0);
        ps.setString(p++, r.createdAt());
        ps.setString(p++, r.lastDownloadAt());
        return p;
    }

    private static ShareRecord read(ResultSet rs) throws SQLException {
        return new ShareRecord(
                rs.getString("share_id"),
                rs.getString("token"),
                rs.getString("file_id"),
                rs.getString("file_name"),
                rs.getString("bucket"),
                rs.getString("project"),
                rs.getLong("size"),
                rs.getString("md5"),
                rs.getString("extension"),
                rs.getString("file_type"),
                rs.getInt("max_download_count"),
                rs.getInt("download_count"),
                rs.getString("expire_time"),
                rs.getInt("is_valid") != 0,
                rs.getString("created_at"),
                rs.getString("last_download_at"));
    }
}
