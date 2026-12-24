package org.lazy.oss.io.repository;

import org.lazy.oss.entity.TrashIndex;
import org.lazy.oss.entity.TrashRecord;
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

/** 回收站索引（SQLite trash_records 表 + id_counters['trash']；桶 / 项目 / 文件三种条目的唯一权威）。 */
@Repository
public class TrashRepository {

    private static final String SELECT_COLUMNS =
            "seq, trash_id, type, file_id, name, bucket, project, trashed_name, size, files, md5, extension, file_type, trash_reason, deleted_at, is_delete";
    private static final String INSERT_COLUMNS =
            "seq, type, file_id, name, bucket, project, trashed_name, size, files, md5, extension, file_type, trash_reason, deleted_at, is_delete, trash_id";

    private final SqliteDatabase database;

    public TrashRepository(SqliteDatabase database) {
        this.database = database;
    }

    public TrashIndex load() {
        return database.read(conn -> {
            List<TrashRecord> trash = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT " + SELECT_COLUMNS + " FROM trash_records ORDER BY seq");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    trash.add(read(rs));
                }
            }
            return new TrashIndex(1, CounterRows.lastId(conn, "trash"), trash);
        });
    }

    public void save(TrashIndex index) {
        TrashIndex value = index.normalized();
        database.write(conn -> {
            sync(conn, value.trash());
            CounterRows.save(conn, "trash", value.lastId());
            return null;
        });
    }

    private static void sync(Connection conn, List<TrashRecord> trash) throws SQLException {
        Map<String, TrashRecord> existing = new HashMap<>();
        Map<String, Integer> seqs = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT " + SELECT_COLUMNS + " FROM trash_records");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String id = rs.getString("trash_id");
                seqs.put(id, rs.getInt("seq"));
                existing.put(id, read(rs));
            }
        }
        Set<String> targetIds = new HashSet<>();
        for (TrashRecord record : trash) {
            targetIds.add(record.trashId());
        }
        try (PreparedStatement delete = conn.prepareStatement(
                "DELETE FROM trash_records WHERE trash_id = ?")) {
            for (String id : existing.keySet()) {
                if (!targetIds.contains(id)) {
                    delete.setString(1, id);
                    delete.addBatch();
                }
            }
            delete.executeBatch();
        }
        try (PreparedStatement insert = conn.prepareStatement(
                "INSERT INTO trash_records (" + INSERT_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
             PreparedStatement update = conn.prepareStatement(
                     "UPDATE trash_records SET seq = ?, type = ?, file_id = ?, name = ?, bucket = ?, "
                             + "project = ?, trashed_name = ?, size = ?, files = ?, md5 = ?, extension = ?, "
                             + "file_type = ?, trash_reason = ?, deleted_at = ?, is_delete = ? WHERE trash_id = ?")) {
            for (int i = 0; i < trash.size(); i++) {
                TrashRecord record = trash.get(i);
                TrashRecord old = existing.get(record.trashId());
                Integer oldSeq = seqs.get(record.trashId());
                if (old != null && old.equals(record) && oldSeq != null && oldSeq == i) {
                    continue;
                }
                if (old == null) {
                    int p = 1;
                    insert.setInt(p++, i);
                    p = bind(insert, p, record);
                    insert.setString(p, record.trashId());
                    insert.addBatch();
                } else {
                    int p = 1;
                    update.setInt(p++, i);
                    p = bind(update, p, record);
                    update.setString(p, record.trashId());
                    update.addBatch();
                }
            }
            insert.executeBatch();
            update.executeBatch();
        }
    }

    private static int bind(PreparedStatement ps, int start, TrashRecord r) throws SQLException {
        int p = start;
        ps.setString(p++, r.type());
        ps.setString(p++, r.fileId());
        ps.setString(p++, r.name());
        ps.setString(p++, r.bucket());
        ps.setString(p++, r.project());
        ps.setString(p++, r.trashedName());
        ps.setLong(p++, r.size());
        ps.setInt(p++, r.files());
        ps.setString(p++, r.md5());
        ps.setString(p++, r.extension());
        ps.setString(p++, r.fileType());
        ps.setString(p++, r.trashReason());
        ps.setString(p++, r.deletedAt());
        ps.setInt(p++, r.isDelete() ? 1 : 0);
        return p;
    }

    private static TrashRecord read(ResultSet rs) throws SQLException {
        return new TrashRecord(
                rs.getString("trash_id"),
                rs.getString("type"),
                rs.getString("file_id"),
                rs.getString("name"),
                rs.getString("bucket"),
                rs.getString("project"),
                rs.getString("trashed_name"),
                rs.getLong("size"),
                rs.getInt("files"),
                rs.getString("md5"),
                rs.getString("extension"),
                rs.getString("file_type"),
                rs.getString("trash_reason"),
                rs.getString("deleted_at"),
                rs.getInt("is_delete") != 0);
    }
}
