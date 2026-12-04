package com.approok.provider.bigquery;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.jar.JarFile;

import com.approok.core.Context;
import com.approok.provider.core.sql.JdbcUrlConnectionPool;

/** Owns Google JDBC connections through the shared AppRook SQL pool. */
public final class BigQueryConnectionPool extends JdbcUrlConnectionPool {
    /** Creates a pool with the selected capacity and prefill policy. */
    public BigQueryConnectionPool(Context context, BigQueryConnectionOptions options, int size, boolean preInitialize) {
        super(context, options, size, preInitialize);
    }

    @Override
    protected Driver driver() {
        return DriverRuntime.getDriver();
    }

    @Override
    public void validateConfiguration() {
        super.validateConfiguration();
        ((BigQueryConnectionOptions) getSqlConnectionOptions()).validateDriverProperties();
    }

    @Override
    public Connection createConnection() throws SQLException {
        validateConfiguration();
        var options = (BigQueryConnectionOptions) getSqlConnectionOptions();
        // The driver logs raw Properties values at FINEST before applying its per-open log setting.
        Driver driver = driver();
        ClassLoader loader = driver.getClass().getClassLoader();
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(loader);
            Connection connection = driver.connect(options.driverUrl(), null);
            if (connection == null) {
                throw new SQLException("The BigQuery JDBC driver could not open a connection");
            }
            return BigQueryJdbcConnection.withEndpointMetadata(connection, options.metadataUrl(), loader);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @Override
    protected boolean validateConnection(Connection connection) {
        // The shared pool already checks isClosed. Driver isValid would submit SELECT 1 on every checkout.
        return true;
    }

    @Override
    protected void configureAutoCommit(Connection connection, boolean autoCommit) throws SQLException {
        // The Google driver rejects even a redundant setter call when sessions are disabled.
        if (connection.getAutoCommit() != autoCommit) connection.setAutoCommit(autoCommit);
    }

    /** Keeps BigQuery's Google HTTP stack separate from other application dependencies. */
    private static final class DriverRuntime {
        private static Driver driver;

        private static synchronized Driver getDriver() {
            if (driver == null) driver = load();
            return driver;
        }

        private static Driver load() {
            Path jar = null;
            URLClassLoader loader = null;
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            try (var bundled = BigQueryConnectionPool.class.getResourceAsStream("/META-INF/approok/bigquery-jdbc.jar")) {
                if (bundled == null) throw new IOException("Bundled BigQuery JDBC driver is missing");
                jar = Files.createTempFile("approok-bigquery-jdbc-", ".jar");
                Files.copy(bundled, jar, StandardCopyOption.REPLACE_EXISTING);
                loader = new URLClassLoader(new URL[]{jar.toUri().toURL()}, driverParent());
                thread.setContextClassLoader(loader);
                Driver driver = Class.forName("com.google.cloud.bigquery.jdbc.BigQueryDriver", true, loader)
                        .asSubclass(Driver.class).getConstructor().newInstance();
                Path driverJar = jar;
                URLClassLoader driverLoader = loader;
                Runtime.getRuntime().addShutdownHook(new Thread(
                        () -> release(driverLoader, driverJar), "approok-bigquery-jdbc-cleanup"));
                return driver;
            } catch (IOException | ReflectiveOperationException | LinkageError | RuntimeException error) {
                release(loader, jar);
                throw new IllegalStateException("Cannot load the bundled BigQuery JDBC driver", error);
            } finally {
                thread.setContextClassLoader(previous);
            }
        }

        private static ClassLoader driverParent() {
            ClassLoader platform = ClassLoader.getPlatformClassLoader();
            ClassLoader application = BigQueryConnectionPool.class.getClassLoader();
            if (application.getResource("io/opentelemetry/api/OpenTelemetry.class") == null
                    || application.getResource("io/opentelemetry/context/Context.class") == null) {
                return platform;
            }
            // Prefer the application's public OpenTelemetry API so UseGlobalOpenTelemetry shares its instance.
            return new ClassLoader(platform) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    if (name.startsWith("io.opentelemetry.api.") || name.startsWith("io.opentelemetry.context.")) {
                        return application.loadClass(name);
                    }
                    return super.loadClass(name, resolve);
                }
            };
        }

        private static void release(URLClassLoader loader, Path jar) {
            try {
                if (loader != null) loader.close();
                if (jar != null) Files.deleteIfExists(jar);
            } catch (IOException failure) {
                System.getLogger(BigQueryConnectionPool.class.getName())
                        .log(System.Logger.Level.WARNING, "Could not release the bundled BigQuery JDBC driver", failure);
            }
        }
    }
}
