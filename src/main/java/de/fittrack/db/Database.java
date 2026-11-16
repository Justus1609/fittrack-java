package de.fittrack.db;

import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteErrorCode;
import org.sqlite.SQLiteException;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Logger;

/**
 * Zugriff auf die SQLite-Datenbank (Port von server/db/database.js).
 *
 * Unterschied zum Original: Node nutzt eine einzige, synchrone Verbindung. Tomcat bedient
 * Anfragen parallel in mehreren Threads. Deshalb:
 *  - kleiner Verbindungspool; PRAGMAs (foreign_keys, busy_timeout) gelten pro Verbindung und
 *    werden für jede Verbindung gesetzt,
 *  - WAL-Modus: Lesen blockiert Schreiben nicht,
 *  - Transaktionen beginnen mit BEGIN IMMEDIATE (Schreibsperre sofort, keine Deadlocks) und sind
 *    zusätzlich innerhalb der JVM nacheinander,
 *  - die Verbindung einer laufenden Transaktion hängt am Thread. Repositories, die innerhalb von
 *    {@link #transaction} aufgerufen werden, laufen automatisch in derselben Transaktion
 *    (wie db.transaction() in better-sqlite3).
 *
 * Globale Schreibsperre (Verbesserung 21): {@link #WRITE_LOCK} lässt in der ganzen JVM immer nur eine
 * Transaktion gleichzeitig laufen. SQLite erlaubt ohnehin nur einen Schreiber; ohne die Sperre würden
 * parallele Transaktionen bis zu BUSY_TIMEOUT_MS in SQLite warten und bei langen Transaktionen mit
 * SQLITE_BUSY scheitern. Mit der fairen Sperre warten sie geordnet in Java. Für eine lokale Anwendung mit
 * wenigen Nutzern ist das richtig. Bei vielen gleichzeitigen Schreibern würde man die Sperre entfernen und
 * sich allein auf BEGIN IMMEDIATE + busy_timeout verlassen (oder auf eine Server-Datenbank wechseln).
 * Lesen ist davon nicht betroffen (WAL-Modus, eigene Verbindungen aus dem Pool).
 */
public final class Database {

    private static final Logger LOG = Logger.getLogger(Database.class.getName());
    private static final int POOL_SIZE = 6;
    private static final int BUSY_TIMEOUT_MS = 10_000;

    private static final ThreadLocal<Connection> TX = new ThreadLocal<>();
    private static final ReentrantLock WRITE_LOCK = new ReentrantLock(true);

    private static volatile String url;
    private static volatile BlockingQueue<Connection> pool;
    private static final List<Connection> ALL = new ArrayList<>();

    private Database() {
    }

    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection c) throws SQLException;
    }

    @FunctionalInterface
    public interface RowMapper<T> {
        T map(ResultSet rs) throws SQLException;
    }

    @FunctionalInterface
    public interface Work<T> {
        T run();
    }

    /** Öffnet die Datenbank, legt das Schema an und ergänzt fehlende Spalten. */
    public static synchronized void init(String dbFile) {
        close();
        try {
            Path path = Path.of(dbFile).toAbsolutePath();
            Files.createDirectories(path.getParent());
            url = "jdbc:sqlite:" + path;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        BlockingQueue<Connection> q = new ArrayBlockingQueue<>(POOL_SIZE);
        try {
            for (int i = 0; i < POOL_SIZE; i++) {
                Connection c = open();
                synchronized (ALL) {
                    ALL.add(c);
                }
                q.add(c);
            }
        } catch (SQLException e) {
            throw new DbException("Datenbank konnte nicht geöffnet werden", e);
        }
        pool = q;
        createSchema();
        migrate();
    }

    private static Connection open() throws SQLException {
        SQLiteConfig config = new SQLiteConfig();
        config.enforceForeignKeys(true);
        config.setBusyTimeout(BUSY_TIMEOUT_MS);
        config.setJournalMode(SQLiteConfig.JournalMode.WAL);
        config.setSynchronous(SQLiteConfig.SynchronousMode.NORMAL);
        config.setTransactionMode(SQLiteConfig.TransactionMode.IMMEDIATE);
        return config.createConnection(url);
    }

    /** Schließt alle Verbindungen (beim Herunterfahren der Anwendung). */
    public static synchronized void close() {
        synchronized (ALL) {
            for (Connection c : ALL) {
                try {
                    c.close();
                } catch (SQLException ignored) {
                    // beim Herunterfahren egal
                }
            }
            ALL.clear();
        }
        pool = null;
    }

    // ------------------------------------------------------------------ Schema

    private static void createSchema() {
        String sql;
        try (InputStream in = Database.class.getResourceAsStream("/schema.sql")) {
            if (in == null) throw new IllegalStateException("schema.sql fehlt im Klassenpfad");
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        // Kommentare entfernen, dann an ";" trennen (das Schema enthält keine Trigger)
        StringBuilder clean = new StringBuilder();
        for (String line : sql.split("\n")) {
            int comment = line.indexOf("--");
            clean.append(comment >= 0 ? line.substring(0, comment) : line).append('\n');
        }
        withConnection(c -> {
            try (Statement st = c.createStatement()) {
                for (String statement : clean.toString().split(";")) {
                    if (!statement.isBlank()) st.executeUpdate(statement.trim());
                }
            }
            return null;
        });
    }

    /**
     * Einfache Migration: fehlende Spalten in bestehenden Datenbanken ergänzen.
     * So bleiben vorhandene Daten erhalten, wenn neue Funktionen dazukommen.
     */
    private static void migrate() {
        ensureColumn("users", "role", "TEXT NOT NULL DEFAULT 'user'");
        ensureColumn("users", "ai_status", "TEXT NOT NULL DEFAULT 'pending'");
        ensureColumn("users", "ai_status_at", "TEXT");
        ensureColumn("users", "token_limit", "INTEGER");
        ensureColumn("ai_usage", "model", "TEXT");
        ensureColumn("ai_usage", "input_tokens", "INTEGER NOT NULL DEFAULT 0");
        ensureColumn("ai_usage", "output_tokens", "INTEGER NOT NULL DEFAULT 0");
        // Erweiterungen: Kalender-Abo, Zwei-Faktor-Anmeldung, Geräteübersicht
        ensureColumn("users", "calendar_token_hash", "TEXT");
        ensureColumn("users", "calendar_created_at", "TEXT");
        ensureColumn("users", "totp_secret_enc", "TEXT");
        ensureColumn("users", "totp_enabled", "INTEGER NOT NULL DEFAULT 0");
        ensureColumn("sessions", "device", "TEXT");
        ensureColumn("sessions", "last_used_at", "TEXT");
        // Erweiterung Insights: Erinnerung an den Tages-Check-in per Telegram
        ensureColumn("telegram_settings", "checkin_enabled", "INTEGER NOT NULL DEFAULT 0");
        ensureColumn("telegram_settings", "checkin_time", "TEXT NOT NULL DEFAULT '21:30'");
        exec("CREATE UNIQUE INDEX IF NOT EXISTS idx_users_calendar ON users(calendar_token_hash) WHERE calendar_token_hash IS NOT NULL");
    }

    /** Größe der Datenbankdatei inkl. WAL-Datei in Byte (für den Systemstatus). */
    public static long fileSizeBytes() {
        String u = url;
        if (u == null) return 0;
        Path path = Path.of(u.substring("jdbc:sqlite:".length()));
        long size = 0;
        for (Path p : List.of(path, Path.of(path + "-wal"))) {
            try {
                if (Files.exists(p)) size += Files.size(p);
            } catch (IOException ignored) {
                // nur Anzeige
            }
        }
        return size;
    }

    private static void ensureColumn(String table, String column, String definition) {
        List<String> columns = query("PRAGMA table_info(" + table + ")", rs -> rs.getString("name"));
        if (!columns.contains(column)) exec("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
    }

    // ------------------------------------------------------------------ Verbindungen und Transaktionen

    /** Führt fn mit einer Verbindung aus: der der laufenden Transaktion oder einer aus dem Pool. */
    public static <T> T withConnection(SqlFunction<T> fn) {
        Connection tx = TX.get();
        try {
            if (tx != null) return fn.apply(tx);
            Connection c = borrow();
            try {
                return fn.apply(c);
            } finally {
                release(c);
            }
        } catch (SQLException e) {
            throw new DbException(e.getMessage(), e);
        }
    }

    /**
     * Führt work in einer Transaktion aus (alles oder nichts). Verschachtelte Aufrufe
     * laufen in der äußeren Transaktion mit.
     */
    public static <T> T transaction(Work<T> work) {
        if (TX.get() != null) return work.run();
        WRITE_LOCK.lock();
        Connection c = null;
        try {
            c = borrow();
            c.setAutoCommit(false); // beginnt mit BEGIN IMMEDIATE
            TX.set(c);
            T result = work.run();
            c.commit();
            return result;
        } catch (SQLException e) {
            rollbackQuietly(c);
            throw new DbException(e.getMessage(), e);
        } catch (RuntimeException | Error e) {
            rollbackQuietly(c);
            throw e;
        } finally {
            TX.remove();
            if (c != null) {
                try {
                    c.setAutoCommit(true);
                } catch (SQLException e) {
                    LOG.warning("[DB] Autocommit konnte nicht zurückgesetzt werden: " + e.getMessage());
                }
                release(c);
            }
            WRITE_LOCK.unlock();
        }
    }

    public static void transaction(Runnable work) {
        transaction(() -> {
            work.run();
            return null;
        });
    }

    private static void rollbackQuietly(Connection c) {
        if (c == null) return;
        try {
            c.rollback();
        } catch (SQLException e) {
            LOG.warning("[DB] Rollback fehlgeschlagen: " + e.getMessage());
        }
    }

    private static Connection borrow() throws SQLException {
        BlockingQueue<Connection> q = pool;
        if (q == null) throw new IllegalStateException("Database.init() wurde nicht aufgerufen.");
        try {
            Connection c = q.poll(30, TimeUnit.SECONDS);
            if (c == null) throw new SQLException("Keine freie Datenbankverbindung (Zeitüberschreitung).");
            return c;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLException("Unterbrochen beim Warten auf eine Datenbankverbindung.", e);
        }
    }

    private static void release(Connection c) {
        BlockingQueue<Connection> q = pool;
        if (q != null && !q.offer(c)) {
            try {
                c.close();
            } catch (SQLException ignored) {
                // Pool voll (nach Neuinitialisierung)
            }
        }
    }

    // ------------------------------------------------------------------ Abfragen

    private static PreparedStatement prepare(Connection c, String sql, Object... params) throws SQLException {
        PreparedStatement ps = c.prepareStatement(sql);
        for (int i = 0; i < params.length; i++) ps.setObject(i + 1, params[i]);
        return ps;
    }

    public static <T> List<T> query(String sql, RowMapper<T> mapper, Object... params) {
        return withConnection(c -> {
            try (PreparedStatement ps = prepare(c, sql, params); ResultSet rs = ps.executeQuery()) {
                List<T> out = new ArrayList<>();
                while (rs.next()) out.add(mapper.map(rs));
                return out;
            }
        });
    }

    /**
     * Genau eine Zeile oder null. Liefert die Abfrage mehr als eine Zeile, ist das ein Fehler im Code
     * (fehlende WHERE-Bedingung oder fehlendes LIMIT 1) und wird sichtbar gemeldet, statt still die erste zu nehmen.
     */
    public static <T> T queryOne(String sql, RowMapper<T> mapper, Object... params) {
        return withConnection(c -> {
            try (PreparedStatement ps = prepare(c, sql, params); ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return null;
                T result = mapper.map(rs);
                if (rs.next()) throw new DbException("queryOne: mehr als eine Zeile für „" + sql + "“ – LIMIT 1 oder genauere Bedingung ergänzen", null);
                return result;
            }
        });
    }

    /** Erste Spalte der ersten Zeile als Zahl (0, wenn leer). */
    public static long queryLong(String sql, Object... params) {
        Long v = queryOne(sql, rs -> rs.getLong(1), params);
        return v == null ? 0 : v;
    }

    /** INSERT/UPDATE/DELETE; liefert die Zahl der geänderten Zeilen. */
    public static int update(String sql, Object... params) {
        return withConnection(c -> {
            try (PreparedStatement ps = prepare(c, sql, params)) {
                return ps.executeUpdate();
            }
        });
    }

    /** INSERT; liefert die ID der neuen Zeile (oder null, wenn nichts eingefügt wurde, z. B. INSERT OR IGNORE). */
    public static Long insert(String sql, Object... params) {
        return withConnection(c -> {
            int changes;
            try (PreparedStatement ps = prepare(c, sql, params)) {
                changes = ps.executeUpdate();
            }
            if (changes == 0) return null;
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT last_insert_rowid()")) {
                rs.next();
                return rs.getLong(1);
            }
        });
    }

    public static void exec(String sql) {
        withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.executeUpdate(sql);
            }
            return null;
        });
    }

    // ------------------------------------------------------------------ Hilfen für Spalten

    /** Ganzzahl-Spalte, die NULL sein darf. */
    public static Long getLongOrNull(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column);
        return rs.wasNull() ? null : v;
    }

    /** Verletzt ein Fehler eine UNIQUE-Bedingung (z. B. doppelte E-Mail)? */
    public static boolean isUniqueViolation(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof SQLiteException se) {
                SQLiteErrorCode code = se.getResultCode();
                return code == SQLiteErrorCode.SQLITE_CONSTRAINT_UNIQUE || code == SQLiteErrorCode.SQLITE_CONSTRAINT_PRIMARYKEY;
            }
        }
        return false;
    }
}
