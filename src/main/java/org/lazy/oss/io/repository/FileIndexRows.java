package org.lazy.oss.io.repository;

import org.lazy.oss.entity.FileRecord;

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

/**
 * files / big_files 两张结构相同的表与 FileIndex 之间的读写转换（包内共用）。
 * 每次保存只对发生变化的行做 INSERT/UPDATE，删除消失的行，并同步 id_counters。
 */
final class FileIndexRows {

    private static final String SELECT_COLUMNS =
            "seq, file_id, user, bucket, project, file_name, extension, file_type, size, md5, "
                    + "is_trash, trash_reason, deleted_at";
    private static final String INSERT_COLUMNS =
            "seq, user, bucket, project, file_name, extension, file_type, size, md5, "
                    + "is_trash, trash_reason, deleted_at, file_id";

    private FileIndexRows() {
    }

    static List<FileRecord> selectAll(Connection conn, String table) throws SQLException {
        List<FileRecord> records = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT " + SELECT_COLUMNS + " FROM " + table + " ORDER BY seq");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                records.add(read(rs));
            }
        }
        return records;
    }

    static String lastId(Connection conn, String kind) throws SQLException {
        return CounterRows.lastId(conn, kind);
    }

    static void save(Connection conn, String table, String kind,
                     List<FileRecord> records, String lastId) throws SQLException {
        Map<String, FileRecord> existing = new HashMap<>();
        Map<String, Integer> seqs = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT " + SELECT_COLUMNS + " FROM " + table);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String id = rs.getString("file_id");
                seqs.put(id, rs.getInt("seq"));
                existing.put(id, read(rs));
            }
        }

        Set<String> targetIds = new HashSet<>();
        for (FileRecord record : records) {
            targetIds.add(record.fileId());
        }
        try (PreparedStatement delete = conn.prepareStatement(
                "DELETE FROM " + table + " WHERE file_id = ?")) {
            for (String id : existing.keySet()) {
                if (!targetIds.contains(id)) {
                    delete.setString(1, id);
                    delete.addBatch();
                }
            }
            delete.executeBatch();
        }

        try (PreparedStatement insert = conn.prepareStatement(
                "INSERT INTO " + table + " (" + INSERT_COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
             PreparedStatement update = conn.prepareStatement(
                     "UPDATE " + table + " SET seq = ?, user = ?, bucket = ?, project = ?, file_name = ?, "
                             + "extension = ?, file_type = ?, size = ?, md5 = ?, is_trash = ?, trash_reason = ?, "
                             + "deleted_at = ? WHERE file_id = ?")) {
            for (int i = 0; i < records.size(); i++) {
                FileRecord record = records.get(i);
                FileRecord old = existing.get(record.fileId());
                Integer oldSeq = seqs.get(record.fileId());
                if (old != null && old.equals(record) && oldSeq != null && oldSeq == i) {
                    continue;
                }
                if (old == null) {
                    int p = 1;
                    insert.setInt(p++, i);
                    p = bindFields(insert, p, record);
                    insert.setString(p, record.fileId());
                    insert.addBatch();
                } else {
                    int p = 1;
                    update.setInt(p++, i);
                    p = bindFields(update, p, record);
                    update.setString(p, record.fileId());
                    update.addBatch();
                }
            }
            insert.executeBatch();
            update.executeBatch();
        }
        CounterRows.save(conn, kind, lastId);
    }

    private static int bindFields(PreparedStatement ps, int start, FileRecord r) throws SQLException {
        int p = start;
        ps.setString(p++, r.user());
        ps.setString(p++, r.bucket());
        ps.setString(p++, r.project());
        ps.setString(p++, r.fileName());
        ps.setString(p++, r.extension());
        ps.setString(p++, r.fileType());
        ps.setLong(p++, r.size());
        ps.setString(p++, r.md5());
        ps.setInt(p++, r.isTrash() ? 1 : 0);
        ps.setString(p++, r.trashReason());
        ps.setString(p++, r.deletedAt());
        return p;
    }

    private static FileRecord read(ResultSet rs) throws SQLException {
        return new FileRecord(
                rs.getString("file_id"),
                rs.getString("user"),
                rs.getString("bucket"),
                rs.getString("project"),
                rs.getString("file_name"),
                rs.getString("extension"),
                rs.getString("file_type"),
                rs.getLong("size"),
                rs.getString("md5"),
                rs.getInt("is_trash") != 0,
                rs.getString("trash_reason"),
                rs.getString("deleted_at"));
    }
}
