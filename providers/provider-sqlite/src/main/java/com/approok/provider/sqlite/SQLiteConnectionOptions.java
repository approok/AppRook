package com.approok.provider.sqlite;

import java.nio.file.Path;

import com.approok.provider.core.sql.SQLConnectionOptions;

/** File and lock-wait settings for an embedded SQLite database. Configure before opening the pool. */
public class SQLiteConnectionOptions extends SQLConnectionOptions {

    /** Creates SQLite settings with a five-second lock wait. Set the database file before opening the pool. */
    public SQLiteConnectionOptions() {
    }

    private static final long serialVersionUID = 1L;

    /**
     * The time in milliseconds SQLite waits for a database lock.
     */
    private int busyTimeoutMillis = 5000;

    /**
     * Sets the local database file. Relative paths are resolved against the working directory.
     * @param database database file path
     * @return these options
     */
    @Override
    public SQLiteConnectionOptions setDatabase(String database) {
        super.setDatabase(database);
        return this;
    }

    /** {@return how long SQLite waits for a database lock, in milliseconds} */
    public int getBusyTimeoutMillis() {
        return busyTimeoutMillis;
    }

    /**
     * Sets SQLite's lock wait. Zero disables waiting.
     * @param busyTimeoutMillis lock wait in milliseconds
     * @return these options
     */
    public SQLiteConnectionOptions setBusyTimeoutMillis(int busyTimeoutMillis) {
        if (busyTimeoutMillis < 0) {
            throw new IllegalArgumentException("SQLite busy timeout must be non-negative");
        }
        this.busyTimeoutMillis = busyTimeoutMillis;
        return this;
    }

    @Override
    public void buildURL() {
        setConnectionURL(databaseUrl());
    }

    String databaseUrl() {
        String database = getDatabase();
        if (database == null || database.isBlank()) {
            throw new IllegalArgumentException("SQLite database file is required");
        }
        return "jdbc:sqlite:" + Path.of(database).toAbsolutePath().toUri().toASCIIString();
    }
}
