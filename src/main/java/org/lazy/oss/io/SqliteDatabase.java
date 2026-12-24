package org.lazy.oss.io;

import org.lazy.oss.common.error.ErrorCode;
import org.lazy.oss.entity.ServerEntity;
import org.lazy.oss.exception.BizException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 数据根唯一的持久化入口：data/oss.db（SQLite）。
 *
 * <p>配置（config / server_config）、单账号（user_account）、普通文件（files）、
 * 大文件（big_files）、分享（share_records）、回收站（trash_records）、
 * 大文件会话（big_file_sessions）与 ID 计数（id_counters）都在这个数据库里。</p>
 *
 * <p>并发模型：单连接 + 可重入锁；写操作用事务包住，异常回滚。SQLite 文件随数据根放在 data/ 下。</p>
 */
@Component
public class SqliteDatabase {

    /** 建表顺序无关（无外键），全部 IF NOT EXISTS 保证幂等。 */
    private static final String[] SCHEMA = {
            """
            CREATE TABLE IF NOT EXISTS config (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                version INTEGER NOT NULL,
                current_user TEXT NOT NULL DEFAULT '',
                current_bucket TEXT NOT NULL DEFAULT '',
                current_project TEXT NOT NULL DEFAULT '',
                max_upload_size INTEGER NOT NULL,
                max_large_upload_size INTEGER NOT NULL,
                upload_chunk_size INTEGER NOT NULL,
                upload_session_ttl_seconds INTEGER NOT NULL,
                upload_max_active_per_user INTEGER NOT NULL,
                size_unit TEXT NOT NULL,
                language TEXT NOT NULL,
                token_ttl_seconds INTEGER NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS server_config (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                version INTEGER NOT NULL,
                enabled INTEGER NOT NULL,
                host TEXT NOT NULL,
                port INTEGER NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS user_account (
                id INTEGER PRIMARY KEY CHECK (id = 1),
                version INTEGER NOT NULL,
                user_id TEXT,
                username TEXT,
                password_hash TEXT,
                password_salt TEXT,
                token TEXT,
                token_issued_at TEXT,
                token_expires_at TEXT,
                current_bucket TEXT,
                current_project TEXT,
                created_at TEXT,
                updated_at TEXT,
                last_login_at TEXT,
                password_changed INTEGER NOT NULL DEFAULT 0,
                avatar TEXT NOT NULL DEFAULT ''
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS files (
                file_id TEXT PRIMARY KEY,
                seq INTEGER NOT NULL,
                user TEXT,
                bucket TEXT,
                project TEXT,
                file_name TEXT,
                extension TEXT,
                file_type TEXT,
                size INTEGER NOT NULL,
                md5 TEXT,
                is_trash INTEGER NOT NULL DEFAULT 0,
                trash_reason TEXT,
                deleted_at TEXT
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS big_files (
                file_id TEXT PRIMARY KEY,
                seq INTEGER NOT NULL,
                user TEXT,
                bucket TEXT,
                project TEXT,
                file_name TEXT,
                extension TEXT,
                file_type TEXT,
                size INTEGER NOT NULL,
                md5 TEXT,
                is_trash INTEGER NOT NULL DEFAULT 0,
                trash_reason TEXT,
                deleted_at TEXT
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS share_records (
                share_id TEXT PRIMARY KEY,
                seq INTEGER NOT NULL,
                token TEXT NOT NULL UNIQUE,
                file_id TEXT,
                file_name TEXT,
                bucket TEXT,
                project TEXT,
                size INTEGER NOT NULL,
                md5 TEXT,
                extension TEXT,
                file_type TEXT,
                max_download_count INTEGER NOT NULL,
                download_count INTEGER NOT NULL,
                expire_time TEXT,
                is_valid INTEGER NOT NULL DEFAULT 1,
                created_at TEXT,
                last_download_at TEXT
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS trash_records (
                trash_id TEXT PRIMARY KEY,
                seq INTEGER NOT NULL,
                type TEXT NOT NULL,
                file_id TEXT,
                name TEXT,
                bucket TEXT,
                project TEXT,
                trashed_name TEXT,
                size INTEGER NOT NULL,
                files INTEGER NOT NULL,
                md5 TEXT,
                extension TEXT,
                file_type TEXT,
                trash_reason TEXT,
                deleted_at TEXT,
                is_delete INTEGER NOT NULL DEFAULT 0
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS big_file_sessions (
                upload_id TEXT PRIMARY KEY,
                version INTEGER NOT NULL,
                file_name TEXT NOT NULL,
                size INTEGER NOT NULL,
                chunk_size INTEGER NOT NULL,
                total_chunks INTEGER NOT NULL,
                md5 TEXT NOT NULL DEFAULT '',
                bucket TEXT NOT NULL,
                project TEXT NOT NULL,
                created_at TEXT NOT NULL,
                expires_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE IF NOT EXISTS id_counters (
                kind TEXT PRIMARY KEY,
                last_id TEXT NOT NULL
            )
            """
    };

    private final DataRootPaths paths;
    private final ReentrantLock lock = new ReentrantLock();
    private Connection connection;

    public SqliteDatabase(DataRootPaths paths) {
        this.paths = paths;
    }

    public Path databaseFile() {
        return paths.databaseFile();
    }

    /**
     * 创建 data/ 目录、打开数据库并建表（幂等）。
     *
     * @return true 表示本次新建了数据库文件
     */
    public boolean initialize() {
        lock.lock();
        try {
            boolean created = !Files.exists(paths.databaseFile());
            ensureOpen();
            return created;
        } catch (SQLException e) {
            throw new BizException(ErrorCode.IO_ERROR, "初始化数据库失败：" + e.getMessage());
        } finally {
            lock.unlock();
        }
    }

    /** 读取操作：单连接 + 独占锁。 */
    public <T> T read(SqlFunction<T> action) {
        lock.lock();
        try {
            return action.apply(ensureOpen());
        } catch (SQLException e) {
            throw new BizException(ErrorCode.IO_ERROR, "数据库查询失败：" + e.getMessage());
        } finally {
            lock.unlock();
        }
    }

    /** 写操作：单连接 + 独占锁 + 事务（异常回滚）。 */
    public <T> T write(SqlFunction<T> action) {
        lock.lock();
        try {
            Connection conn = ensureOpen();
            boolean previous = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                T result = action.apply(conn);
                conn.commit();
                return result;
            } catch (SQLException | RuntimeException e) {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                    // 回滚失败时保留原始异常
                }
                throw e;
            } finally {
                try {
                    conn.setAutoCommit(previous);
                } catch (SQLException ignored) {
                    // 恢复自动提交失败不影响结果
                }
            }
        } catch (SQLException e) {
            throw new BizException(ErrorCode.IO_ERROR, "数据库写入失败：" + e.getMessage());
        } finally {
            lock.unlock();
        }
    }

    /** 关闭连接（重置数据根前调用，释放 Windows 文件锁）。 */
    public void close() {
        lock.lock();
        try {
            if (connection != null) {
                try {
                    connection.close();
                } catch (SQLException ignored) {
                    // 关闭失败不阻塞重置
                }
                connection = null;
            }
        } finally {
            lock.unlock();
        }
    }

    private Connection ensureOpen() throws SQLException {
        if (connection != null && !connection.isClosed()) {
            return connection;
        }
        try {
            Files.createDirectories(paths.dataDir());
        } catch (IOException e) {
            throw new BizException(ErrorCode.DIRECTORY_CREATE_FAILED,
                    "创建目录失败：" + paths.dataDir() + "，" + e.getMessage());
        }
        Connection conn = DriverManager.getConnection(
                "jdbc:sqlite:" + paths.databaseFile().toAbsolutePath());
        try (Statement statement = conn.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 5000");
        }
        createSchema(conn);
        connection = conn;
        return conn;
    }

    private static void createSchema(Connection conn) throws SQLException {
        boolean previous = conn.getAutoCommit();
        conn.setAutoCommit(false);
        try {
            try (Statement statement = conn.createStatement()) {
                for (String ddl : SCHEMA) {
                    statement.execute(ddl);
                }
            }
            conn.commit();
        } catch (SQLException e) {
            try {
                conn.rollback();
            } catch (SQLException ignored) {
                // 保留原始异常
            }
            throw e;
        } finally {
            conn.setAutoCommit(previous);
        }
    }

    /**
     * Spring 启动前读取 data/oss.db 里的 server_config（监听开关、host、port）。
     *
     * <p>数据库文件、server_config 表或记录不存在时返回默认配置，且不会创建任何文件；
     * 数据库损坏或结构非法时抛 {@link BizException}（不静默重置）。</p>
     */
    public static ServerEntity readServerConfig(Path databaseFile) {
        return readServerConfig(databaseFile, "localhost");
    }

    /**
     * 读取 server_config；数据库文件、表或记录不存在时返回以 defaultHost 为 host 的默认配置
     * （不创建任何文件）。已有记录时原样使用记录里的 host。
     */
    public static ServerEntity readServerConfig(Path databaseFile, String defaultHost) {
        ServerEntity defaults = ServerEntity.defaults(defaultHost);
        if (databaseFile == null || !Files.exists(databaseFile)) {
            return defaults;
        }
        try (Connection conn = DriverManager.getConnection(
                "jdbc:sqlite:" + databaseFile.toAbsolutePath());
             Statement statement = conn.createStatement()) {
            try (ResultSet check = statement.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'server_config'")) {
                if (!check.next()) {
                    return defaults;
                }
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT version, enabled, host, port FROM server_config WHERE id = 1")) {
                if (!rs.next()) {
                    return defaults;
                }
                return new ServerEntity(rs.getInt("version"), rs.getInt("enabled") != 0,
                        rs.getString("host"), rs.getInt("port")).normalized();
            }
        } catch (SQLException e) {
            throw new BizException(ErrorCode.IO_ERROR,
                    "读取数据库配置失败：" + databaseFile + "，" + e.getMessage());
        }
    }

    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection connection) throws SQLException;
    }
}
