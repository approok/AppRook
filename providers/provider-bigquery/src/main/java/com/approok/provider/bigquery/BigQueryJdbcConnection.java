package com.approok.provider.bigquery;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** Keeps the Google driver's credential-bearing URL out of standard JDBC metadata. */
final class BigQueryJdbcConnection {
    private BigQueryJdbcConnection() {}

    static Connection withEndpointMetadata(Connection connection, String endpoint, ClassLoader loader) {
        return (Connection) wrap(Connection.class, connection, null, null, endpoint, loader);
    }

    private static Object wrap(Class<?> type, Object delegate, Connection connection, Statement statement,
                               String endpoint, ClassLoader loader) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, arguments) -> {
            String name = method.getName();
            if (type == DatabaseMetaData.class && name.equals("getURL")) return endpoint;
            if (connection != null && name.equals("getConnection")) return connection;
            if (statement != null && name.equals("getStatement")) return statement;

            Object result = invoke(proxy, delegate, method, arguments, loader);
            if (result == proxy) return proxy;
            Connection owner = proxy instanceof Connection self ? self : connection;
            Statement parent = proxy instanceof Statement self ? self : statement;
            return switch (result) {
                case DatabaseMetaData metadata -> wrap(DatabaseMetaData.class, metadata, owner, null, endpoint, loader);
                case CallableStatement child -> wrap(CallableStatement.class, child, owner, null, endpoint, loader);
                case PreparedStatement child -> wrap(PreparedStatement.class, child, owner, null, endpoint, loader);
                case Statement child -> wrap(Statement.class, child, owner, null, endpoint, loader);
                case ResultSet rows -> wrap(ResultSet.class, rows, owner, parent, endpoint, loader);
                case null, default -> result;
            };
        });
    }

    private static Object invoke(Object proxy, Object delegate, Method method, Object[] args,
                                 ClassLoader loader) throws Throwable {
        return switch (method.getName()) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            case "toString" -> "BigQuery " + method.getDeclaringClass().getSimpleName();
            case "isWrapperFor" -> ((Class<?>) args[0]).isInstance(proxy);
            case "unwrap" -> {
                Class<?> type = (Class<?>) args[0];
                if (!type.isInstance(proxy)) throw new SQLException("Cannot unwrap BigQuery JDBC object to " + type.getName());
                yield type.cast(proxy);
            }
            default -> {
                Thread thread = Thread.currentThread();
                ClassLoader previous = thread.getContextClassLoader();
                try {
                    thread.setContextClassLoader(loader);
                    yield method.invoke(delegate, args);
                } catch (InvocationTargetException error) {
                    throw error.getCause();
                } finally {
                    thread.setContextClassLoader(previous);
                }
            }
        };
    }
}
