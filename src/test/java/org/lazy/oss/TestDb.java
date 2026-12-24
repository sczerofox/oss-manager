package org.lazy.oss;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** 测试用 SQLite 直连工具：读取/构造 data/oss.db 中的数据（替代原来直接读写 JSON 文件）。 */
public final class TestDb {

    private TestDb() {
    }

    public static Connection open(Path root) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + root.resolve("data/oss.db").toAbsolutePath());
    }

    public static void exec(Path root, String sql, Object... params) {
        try (Connection conn = open(root); PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String queryString(Path root, String sql, Object... params) {
        try (Connection conn = open(root); PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public static long queryLong(Path root, String sql, Object... params) {
        try (Connection conn = open(root); PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public static List<String> queryStrings(Path root, String sql, Object... params) {
        List<String> values = new ArrayList<>();
        try (Connection conn = open(root); PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    values.add(rs.getString(1));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return values;
    }

    private static void bind(PreparedStatement ps, Object... params) throws SQLException {
        for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
        }
    }
}
