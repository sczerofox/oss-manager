package org.lazy.oss.io.repository;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** id_counters 表（记录各类 ID 当日已分配的最大值）的读写。 */
final class CounterRows {

    private CounterRows() {
    }

    static String lastId(Connection conn, String kind) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT last_id FROM id_counters WHERE kind = ?")) {
            ps.setString(1, kind);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "";
            }
        }
    }

    static void save(Connection conn, String kind, String lastId) throws SQLException {
        if (lastId == null || lastId.isEmpty()) {
            try (PreparedStatement delete = conn.prepareStatement(
                    "DELETE FROM id_counters WHERE kind = ?")) {
                delete.setString(1, kind);
                delete.executeUpdate();
            }
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "INSERT INTO id_counters (kind, last_id) VALUES (?, ?) "
                        + "ON CONFLICT(kind) DO UPDATE SET last_id = excluded.last_id")) {
            ps.setString(1, kind);
            ps.setString(2, lastId);
            ps.executeUpdate();
        }
    }
}
