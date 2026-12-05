package com.approok.mqtt.broker;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;

import io.netty.handler.codec.mqtt.MqttQoS;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.ScheduledFuture;

/** Single-writer MQTT store. Responses wait for a FULL WAL commit. */
final class MqttJournal implements AutoCloseable {
    private static final int APPLICATION_ID = 0x41524d51; // ARMQ
    private static final String SESSION_KEY = "(SELECT key FROM sessions WHERE client=?)";
    private static final int MAX_BATCH_MUTATIONS = 128;
    private static final int MAX_BATCH_RESPONSES = 256;
    private static final long MAX_BATCH_DELAY_MILLIS = 1;
    private final FileChannel owner;
    private final Connection database;
    private final EventExecutor writer;
    private final Consumer<SQLException> onFailure;
    // All keys are fixed mutation statements. SQLite closes their handles with this connection.
    private final Map<String, PreparedStatement> statements = new HashMap<>();
    private final ArrayDeque<Runnable> committedResponses = new ArrayDeque<>();
    private ScheduledFuture<?> scheduledCommit;
    private int batchMutations;
    private long revision;
    private long committedRevision;
    private boolean hasExpiry;
    private boolean failed;
    private SQLException commitFailure;

    private MqttJournal(FileChannel owner, Connection database, EventExecutor writer, Consumer<SQLException> onFailure) {
        this.owner = owner;
        this.database = database;
        this.writer = writer;
        this.onFailure = onFailure;
    }

    static MqttJournal open(Path directory, EventExecutor writer, Consumer<SQLException> onFailure) throws Exception {
        Files.createDirectories(directory);
        var owner = FileChannel.open(directory.resolve("broker.lock"), CREATE, WRITE);
        try {
            try {
                if (owner.tryLock() == null) throw new IOException("MQTT journal directory already in use");
            } catch (OverlappingFileLockException busy) {
                throw new IOException("MQTT journal directory already in use", busy);
            }
            try {
                Class.forName("org.sqlite.JDBC");
            } catch (ClassNotFoundException missing) {
                throw new IllegalStateException("Journal storage requires org.xerial:sqlite-jdbc on the runtime classpath", missing);
            }
            var database = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("broker.db").toUri().toASCIIString());
            try {
                var journal = new MqttJournal(owner, database, writer, onFailure);
                journal.initialize();
                return journal;
            } catch (Exception | Error failure) {
                database.close();
                throw failure;
            }
        } catch (LinkageError unavailable) {
            owner.close();
            throw new IllegalStateException("Cannot load SQLite JDBC native runtime", unavailable);
        } catch (Exception | Error failure) {
            owner.close();
            throw failure;
        }
    }

    private void initialize() throws SQLException {
        try (var sql = database.createStatement()) {
            int application = Integer.parseInt(scalar("PRAGMA application_id"));
            int version = Integer.parseInt(scalar("PRAGMA user_version"));
            boolean fresh = application == 0 && version == 0 && "0".equals(scalar("SELECT count(*) FROM sqlite_schema"));
            if (!fresh && (application != APPLICATION_ID || (version != 1 && version != 2))) throw new SQLException("Unknown MQTT journal format");
            hasExpiry = version == 2;
            if (!"wal".equalsIgnoreCase(scalar("PRAGMA journal_mode=WAL"))) throw new SQLException("WAL mode unavailable");
            sql.execute("PRAGMA synchronous=FULL");
            sql.execute("PRAGMA busy_timeout=3000");
            sql.execute("PRAGMA foreign_keys=ON");
            if (fresh) {
                database.setAutoCommit(false);
                try {
                    sql.execute("CREATE TABLE sessions (key INTEGER PRIMARY KEY, client TEXT NOT NULL UNIQUE)");
                    sql.execute("""
                            CREATE TABLE subscriptions (session INTEGER NOT NULL REFERENCES sessions ON DELETE CASCADE,
                              topic TEXT NOT NULL, qos INTEGER NOT NULL CHECK(qos IN (0,1)), PRIMARY KEY(session,topic))
                            """);
                    sql.execute("""
                            CREATE TABLE deliveries (seq INTEGER PRIMARY KEY, session INTEGER NOT NULL REFERENCES sessions ON DELETE CASCADE,
                              id INTEGER NOT NULL CHECK(id BETWEEN 1 AND 65535), topic TEXT NOT NULL, payload BLOB NOT NULL,
                              bytes INTEGER NOT NULL CHECK(bytes > 0), sent INTEGER NOT NULL DEFAULT 0 CHECK(sent IN (0,1)), UNIQUE(session,id))
                            """);
                    sql.execute("PRAGMA application_id=" + APPLICATION_ID);
                    sql.execute("PRAGMA user_version=1");
                    database.commit();
                } catch (SQLException error) {
                    database.rollback();
                    throw error;
                }
                database.setAutoCommit(true);
            }
            if (!"ok".equals(scalar("PRAGMA quick_check"))) throw new SQLException("Corrupt MQTT journal");
            try (var violations = sql.executeQuery("PRAGMA foreign_key_check")) {
                if (violations.next()) throw new SQLException("Orphaned MQTT journal record");
            }
        }
    }

    private String scalar(String query) throws SQLException {
        try (var sql = database.createStatement(); var row = sql.executeQuery(query)) {
            if (!row.next()) throw new SQLException("Missing MQTT journal metadata");
            return row.getString(1);
        }
    }

    void recover(MqttBrokerServer broker, MqttBrokerConfig.Limits limits, long now, boolean mqtt5) throws SQLException {
        if (mqtt5 && !hasExpiry) changeExpirySchema(true);
        if (hasExpiry) {
            expireBeforeRecovery(now);
            if (!mqtt5 && "0".equals(scalar("""
                    SELECT EXISTS (SELECT 1 FROM sessions WHERE expiry_seconds<>4294967295 OR expires_at IS NOT NULL)
                    """))) changeExpirySchema(false);
        }
        try (var sql = database.createStatement()) {
            try (var rows = sql.executeQuery(hasExpiry ? "SELECT client,expiry_seconds,expires_at FROM sessions"
                    : "SELECT client FROM sessions")) {
                while (rows.next()) {
                    broker.restoreSession(rows.getString(1), hasExpiry ? rows.getLong(2) : MqttSession.NO_EXPIRY,
                            hasExpiry ? rows.getLong(3) : 0);
                }
            }
            try (var rows = sql.executeQuery("SELECT client,topic,qos FROM subscriptions JOIN sessions ON key=session")) {
                while (rows.next()) {
                    if (!broker.storedSession(rows.getString(1)).subscribe(rows.getString(2), MqttQoS.valueOf(rows.getInt(3))))
                        throw new SQLException("Recovered subscriptions exceed MQTT limits");
                }
            }
            try (var rows = sql.executeQuery("""
                    SELECT client,id,topic,bytes,sent,length(payload),payload FROM deliveries
                    JOIN sessions ON key=session ORDER BY seq
                    """)) {
                while (rows.next()) {
                    long bytes = rows.getLong(4);
                    if (bytes < 1 || bytes > limits.maxPacketBytes() || bytes > limits.maxInflightBytesTotal()
                            || rows.getLong(6) > bytes)
                        throw new SQLException("Recovered delivery exceeds packet limit");
                    broker.storedSession(rows.getString(1)).restoreDelivery(rows.getInt(2), rows.getString(3),
                            rows.getBytes(7), (int) bytes, rows.getBoolean(5));
                }
            }
        }
    }

    private void changeExpirySchema(boolean enable) throws SQLException {
        database.setAutoCommit(false);
        try (var sql = database.createStatement()) {
            if (enable) {
                sql.execute("""
                        ALTER TABLE sessions ADD COLUMN expiry_seconds INTEGER NOT NULL DEFAULT 4294967295
                        CHECK(expiry_seconds BETWEEN 0 AND 4294967295)
                        """);
                sql.execute("ALTER TABLE sessions ADD COLUMN expires_at INTEGER CHECK(expires_at > 0)");
                sql.execute("PRAGMA user_version=2");
            } else {
                sql.execute("ALTER TABLE sessions DROP COLUMN expires_at");
                sql.execute("ALTER TABLE sessions DROP COLUMN expiry_seconds");
                sql.execute("PRAGMA user_version=1");
            }
            database.commit();
        } catch (SQLException error) {
            database.rollback();
            throw error;
        } finally {
            database.setAutoCommit(true);
        }
        hasExpiry = enable;
    }

    private void expireBeforeRecovery(long now) throws SQLException {
        database.setAutoCommit(false);
        try (var startAbandonedExpiry = database.prepareStatement("""
                     UPDATE sessions SET expires_at=? + expiry_seconds * 1000
                     WHERE expiry_seconds > 0 AND expiry_seconds < ? AND expires_at IS NULL
                     """);
             var removeExpired = database.prepareStatement("DELETE FROM sessions WHERE expiry_seconds=0 OR expires_at<=?")) {
            // A crash may leave an active session without an observed disconnect time.
            startAbandonedExpiry.setLong(1, now);
            startAbandonedExpiry.setLong(2, MqttSession.NO_EXPIRY);
            startAbandonedExpiry.executeUpdate();
            removeExpired.setLong(1, now);
            removeExpired.executeUpdate();
            database.commit();
        } catch (SQLException error) {
            database.rollback();
            throw error;
        } finally {
            database.setAutoCommit(true);
        }
    }

    private void update(String sql, Object... values) {
        if (batchMutations == MAX_BATCH_MUTATIONS) flush();
        if (failed) throw new IllegalStateException("MQTT journal failed");
        try {
            var command = statements.get(sql);
            if (command == null) {
                command = database.prepareStatement(sql);
                statements.put(sql, command);
            }
            try {
                if (database.getAutoCommit()) database.setAutoCommit(false);
                for (int i = 0; i < values.length; i++) command.setObject(i + 1, values[i]);
                if (command.executeUpdate() != 1) throw new SQLException("Unexpected MQTT journal row count");
                command.clearParameters();
            } catch (SQLException writeError) {
                statements.remove(sql);
                try {
                    command.close();
                } catch (SQLException closeError) {
                    writeError.addSuppressed(closeError);
                }
                throw writeError;
            }
        } catch (SQLException error) {
            fail(error);
            throw new IllegalStateException("MQTT journal write failed", error);
        }
        revision++;
        if (batchMutations++ == 0)
            scheduledCommit = writer.schedule(this::flush, MAX_BATCH_DELAY_MILLIS, TimeUnit.MILLISECONDS);
    }

    long revision() { return revision; }
    boolean pending(long requiredRevision) { return requiredRevision > committedRevision; }

    void afterCommit(Runnable response) {
        if (failed) return;
        if (batchMutations == 0) {
            response.run();
            return;
        }
        committedResponses.addLast(response);
        if (committedResponses.size() == MAX_BATCH_RESPONSES) flush();
    }

    void flush() {
        if (batchMutations == 0) return;
        clearBatch();
        try {
            database.commit();
        } catch (SQLException error) {
            commitFailure = error;
            fail(error);
            return;
        }
        committedRevision = revision;
        while (!committedResponses.isEmpty()) committedResponses.removeFirst().run();
    }

    void finish() {
        flush();
        if (commitFailure != null) throw new IllegalStateException("MQTT journal commit failed", commitFailure);
    }

    private void clearBatch() {
        batchMutations = 0;
        if (scheduledCommit != null) {
            scheduledCommit.cancel(false);
            scheduledCommit = null;
        }
    }

    private void fail(SQLException error) {
        failed = true;
        clearBatch();
        committedResponses.clear();
        try {
            if (!database.getAutoCommit()) database.rollback();
        } catch (SQLException rollbackError) {
            error.addSuppressed(rollbackError);
        }
        onFailure.accept(error);
    }

    boolean failed() { return failed; }

    void createSession(String client) { createSession(client, MqttSession.NO_EXPIRY); }

    void createSession(String client, long expirySeconds) {
        if (expirySeconds == MqttSession.NO_EXPIRY) update("INSERT INTO sessions(client) VALUES(?)", client);
        else update("INSERT INTO sessions(client,expiry_seconds) VALUES(?,?)", client, expirySeconds);
    }

    void updateSessionExpiry(String client, long expirySeconds, long deadline) {
        update("UPDATE sessions SET expiry_seconds=?,expires_at=? WHERE client=?",
                expirySeconds, deadline == 0 ? null : deadline, client);
    }
    void deleteSession(String client) { update("DELETE FROM sessions WHERE client=?", client); }

    void subscribe(String client, String topic, MqttQoS qos) {
        update("INSERT INTO subscriptions VALUES(" + SESSION_KEY + ",?,?) ON CONFLICT(session,topic) DO UPDATE SET qos=excluded.qos",
                client, topic, qos.value());
    }

    void unsubscribe(String client, String topic) {
        update("DELETE FROM subscriptions WHERE session=" + SESSION_KEY + " AND topic=?", client, topic);
    }

    void enqueue(String client, int id, String topic, byte[] payload, int bytes) {
        update("INSERT INTO deliveries(session,id,topic,payload,bytes) VALUES(" + SESSION_KEY + ",?,?,?,?)", client, id, topic, payload, bytes);
    }

    void markSent(String client, int id) { update("UPDATE deliveries SET sent=1 WHERE session=" + SESSION_KEY + " AND id=?", client, id); }
    void acknowledge(String client, int id) { update("DELETE FROM deliveries WHERE session=" + SESSION_KEY + " AND id=?", client, id); }

    @Override public void close() {
        try (owner; database) {
            // The database closes before its ownership lock is released.
        } catch (SQLException | IOException error) {
            throw new IllegalStateException("Cannot close MQTT journal", error);
        }
    }
}
