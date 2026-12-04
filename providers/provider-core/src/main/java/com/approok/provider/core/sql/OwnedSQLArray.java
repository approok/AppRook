package com.approok.provider.core.sql;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** A driver array whose standalone pool lease is returned only when free is called. */
final class OwnedSQLArray implements Array {
    private final Array delegate;
    private final Runnable release;
    private final AtomicBoolean freed = new AtomicBoolean();
    /** Attaches a driver array to its lease-return action. */
    OwnedSQLArray(Array delegate, Runnable release) { this.delegate = delegate; this.release = release; }
    /** Returns the vendor object for JDBC parameter binding on a compatible connection. */
    Array driverArray() { return delegate; }
    /** Returns the driver's element type name. */
    @Override public String getBaseTypeName() throws SQLException { return delegate.getBaseTypeName(); }
    /** Returns the JDBC element type. */
    @Override public int getBaseType() throws SQLException { return delegate.getBaseType(); }
    /** Returns all array values using driver conversion rules. */
    @Override public Object getArray() throws SQLException { return delegate.getArray(); }
    /** Returns all values using the supplied SQL type map. */
    @Override public Object getArray(Map<String, Class<?>> map) throws SQLException { return delegate.getArray(map); }
    /** Returns a one-based slice of array values. */
    @Override public Object getArray(long index, int count) throws SQLException { return delegate.getArray(index, count); }
    /** Returns a one-based slice using a SQL type map. */
    @Override public Object getArray(long index, int count, Map<String, Class<?>> map) throws SQLException { return delegate.getArray(index, count, map); }
    /** Returns the driver's array cursor. Close the cursor before freeing this array. */
    @Override public ResultSet getResultSet() throws SQLException { return delegate.getResultSet(); }
    /** Returns an array cursor using the supplied SQL type map. */
    @Override public ResultSet getResultSet(Map<String, Class<?>> map) throws SQLException { return delegate.getResultSet(map); }
    /** Returns a cursor over a one-based slice. */
    @Override public ResultSet getResultSet(long index, int count) throws SQLException { return delegate.getResultSet(index, count); }
    /** Returns a slice cursor using the supplied SQL type map. */
    @Override public ResultSet getResultSet(long index, int count, Map<String, Class<?>> map) throws SQLException { return delegate.getResultSet(index, count, map); }
    /** Frees the driver resource and returns its lease once, including after a free failure. */
    @Override public void free() throws SQLException {
        if (!freed.compareAndSet(false, true)) return;
        try { delegate.free(); } finally { release.run(); }
    }
}
