package com.approok.provider.integration;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Objects;
import java.util.Properties;
import java.util.StringJoiner;
import java.util.regex.Pattern;

import org.postgresql.PGProperty;
import org.postgresql.util.URLCoder;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.YugabyteDBYSQLContainer;
import org.testcontainers.mariadb.MariaDBContainer;
import org.testcontainers.mssqlserver.MSSQLServerContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.microsoft.sqlserver.jdbc.SQLServerDriver;
import com.mysql.cj.conf.ConnectionUrl;
import com.approok.provider.core.sql.SQLConnectionOptions;
import com.approok.provider.core.sql.SQLConnectionPool;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.TransactionOptions;
import com.approok.provider.core.sql.types.LetterCaseType;
import com.approok.provider.mariadb.MariaDbConnectionOptions;
import com.approok.provider.mariadb.MariaDbConnectionPool;
import com.approok.provider.mariadb.MariaDbProvider;
import com.approok.provider.mssql.*;
import com.approok.provider.mysql.*;
import com.approok.provider.oracle.*;
import com.approok.provider.postgresql.*;
import com.approok.provider.yugabytedb.*;

/**
 * Defines the backend fixtures, JDBC drivers and session probes used by the live suite.
 * A running database may be backed by a test container or by the configured external server.
 */
enum SqlDatabase {
    /** Mysql. */
    MYSQL("jdbc:mysql:", "com.mysql.cj.jdbc.Driver", "MySQL", "mysql:8.4.0",
            "select cast(connection_id() as char) as sid"),
    /**
     * The MariaDB Connector/J test engine and container settings.
     */
    MARIADB("jdbc:mariadb:", "org.mariadb.jdbc.Driver", "MariaDB", "mariadb:11.8.6-noble",
            "select cast(connection_id() as char) as sid"),
    /** Postgresql. */
    POSTGRESQL("jdbc:postgresql:", "org.postgresql.Driver", "PostgreSQL", "postgres:16.4",
            "select cast(pg_backend_pid() as varchar(32)) as sid"),
    /** Mssql. */
    MSSQL("jdbc:sqlserver:", "com.microsoft.sqlserver.jdbc.SQLServerDriver", "Microsoft SQL Server",
            "mcr.microsoft.com/mssql/server:2022-CU20-ubuntu-22.04", "select cast(@@spid as varchar(32)) as sid"),
    /** Oracle. */
    ORACLE("jdbc:oracle:", "oracle.jdbc.OracleDriver", "Oracle", "gvenzl/oracle-free:23.5-slim-faststart",
            "select sys_context('USERENV', 'SID') as sid from dual"),
    /** Yugabytedb. */
    YUGABYTEDB("jdbc:yugabytedb:", "com.yugabyte.Driver", "PostgreSQL", "yugabytedb/yugabyte:2026.1.2.0-b137",
            "select cast(pg_backend_pid() as varchar(32)) as sid");

    private static final String CONTAINER_DATABASE = "approok_it";
    private static final SqlTestSettings SETTINGS = SqlTestSettings.SYSTEM;

    /** JDBC prefix. */
    final String jdbcPrefix;
    /** Driver. */
    final String driver;
    /** Product. */
    final String product;
    /** Default image. */
    final String defaultImage;
    /** Session SQL. */
    final String sessionSql;

    /** Records the expected driver, server product and session identity query. */
    SqlDatabase(String jdbcPrefix, String driver, String product, String image, String sessionSql) {
        this.jdbcPrefix = jdbcPrefix;
        this.driver = driver;
        this.product = product;
        this.defaultImage = image;
        this.sessionSql = sessionSql;
    }

    /**
     * Acquires the configured live database fixture for this backend.
     * @return a fixture the caller must close
     * @throws Exception if the backend cannot be initialized
     */
    RunningDatabase start() throws Exception {
        Class.forName(driver);
        String mode = SETTINGS.mode();
        if ("external".equals(mode)) {
            String prefix = name() + "_";
            String url = requiredEnvironment(prefix + "URL", false);
            if (!url.startsWith(jdbcPrefix)) {
                throw new IllegalArgumentException(SqlTestSettings.ENVIRONMENT_PREFIX + prefix + "URL must use " + jdbcPrefix);
            }
            return new RunningDatabase(this, url, requiredEnvironment(prefix + "USER", false),
                    requiredEnvironment(prefix + "PASSWORD", true), null);
        }
        if (!"docker".equals(mode)) throw new IllegalArgumentException("approok.it.mode must be docker or external");
        String image = SETTINGS.image(name(), defaultImage);
        JdbcDatabaseContainer<?> container = switch (this) {
            case MYSQL -> new MySQLContainer(image).withDatabaseName(CONTAINER_DATABASE);
            case MARIADB -> new MariaDBContainer(image).withDatabaseName(CONTAINER_DATABASE)
                    .withUrlParam("sslMode", "disable");
            case POSTGRESQL -> new PostgreSQLContainer(image).withDatabaseName(CONTAINER_DATABASE);
            case MSSQL -> {
                if (!SETTINGS.acceptsMssqlLicense()) {
                    throw new IllegalStateException("SQL Server container requires explicit license acceptance: "
                            + "-AcceptMssqlLicense or -Dapprook.it.acceptMssqlLicense=true (see docs/sql-integration-tests.md)");
                }
                yield new MSSQLServerContainer(image).acceptLicense();
            }
            case ORACLE -> new OracleContainer(image);
            case YUGABYTEDB -> new YugabyteDBYSQLContainer(image);
        };
        container.withStartupTimeout(Duration.ofMinutes(5));
        try {
            container.start();
            return new RunningDatabase(this, container.getJdbcUrl(), container.getUsername(), container.getPassword(), container);
        } catch (Throwable failure) {
            try { container.close(); } catch (Throwable cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    /** Requires explicit external test credentials; an empty password is permitted. */
    private static String requiredEnvironment(String suffix, boolean allowEmpty) {
        String value = SETTINGS.environment(suffix);
        if (value == null || (!allowEmpty && value.isBlank())) {
            throw new IllegalStateException("Missing " + SqlTestSettings.ENVIRONMENT_PREFIX + suffix
                    + "; configure a dedicated test database (see docs/sql-integration-tests.md)");
        }
        return value;
    }

    /**
     * Identifies a duplicate primary key using the native server error rather than exception text.
     *
     * @param error underlying failure
     * @return whether duplicate key is set
     */
    boolean isDuplicateKey(SQLException error) {
        return switch (this) {
            case MYSQL, MARIADB -> error.getErrorCode() == 1062 && "23000".equals(error.getSQLState());
            case POSTGRESQL, YUGABYTEDB -> "23505".equals(error.getSQLState());
            case MSSQL -> (error.getErrorCode() == 2627 || error.getErrorCode() == 2601)
                    && "23000".equals(error.getSQLState());
            case ORACLE -> error.getErrorCode() == 1 && "23000".equals(error.getSQLState());
        };
    }

    /**
     * Uses InnoDB explicitly so MySQL DML participates in rollback.
     *
     * @return the table suffix
     */
    String tableSuffix() { return this == MYSQL || this == MARIADB ? " engine=InnoDB" : ""; }

    /** Owns a disposable container or borrows a caller-owned test endpoint. Credentials are never printed. */
    static final class RunningDatabase implements AutoCloseable {
        private static final Pattern ORACLE_EASY_CONNECT =
                Pattern.compile("jdbc:oracle:thin:@(?://)?([A-Za-z0-9._-]+):([0-9]{1,5})/([A-Za-z0-9._$-]+)");

        private final SqlDatabase engine;
        private final String url;
        private final String user;
        private final String password;
        private final JdbcDatabaseContainer<?> container;

        /** Keeps connection details and optional container ownership for one engine's test class. */
        private RunningDatabase(SqlDatabase engine, String url, String user, String password, JdbcDatabaseContainer<?> container) {
            this.engine = engine;
            this.url = url;
            this.user = user;
            this.password = password;
            this.container = container;
        }

        /**
         * Creates an independent observer connection using the same vendor driver as the adapter.
         *
         * @return the connect
         * @throws SQLException the JDBC driver reports a database or connection error
         */
        Connection connect() throws SQLException { return DriverManager.getConnection(url, properties()); }

        /**
         * Builds YugabyteDB connection settings for the active test target.
         *
         * @return the options to pass to a YugabyteDB provider
         */
        YgSQLConnectionOptions yugabyteOptions() {
            Properties parsed = Objects.requireNonNull(com.yugabyte.Driver.parseURL(url, properties()),
                    "Invalid YugabyteDB test JDBC URL");
            String[] hosts = com.yugabyte.PGProperty.PG_HOST.getOrDefault(parsed).split(",");
            String[] ports = com.yugabyte.PGProperty.PG_PORT.getOrDefault(parsed).split(",");
            int last = hosts.length - 1;
            StringJoiner hostList = new StringJoiner(",");
            // The options append the final port to the host list when building the JDBC URL.
            for (int i = 0; i < last; i++) {
                hostList.add(hosts[i] + ":" + ports[i]);
            }
            hostList.add(hosts[last]);
            var options = new YgSQLConnectionOptions()
                    .setHost(hostList.toString())
                    .setPort(Integer.parseInt(ports[last]))
                    .setDatabase(com.yugabyte.util.URLCoder.encode(com.yugabyte.PGProperty.PG_DBNAME.getOrDefault(parsed)))
                    .setUser(com.yugabyte.PGProperty.USER.getOrDefault(parsed))
                    .setPassword(com.yugabyte.PGProperty.PASSWORD.getOrDefault(parsed));
            options.setLoadBalance(false);
            options.setConnectTimeOut(Integer.parseInt(com.yugabyte.PGProperty.CONNECT_TIMEOUT.getOrDefault(parsed)));
            options.setSocketTimeout(Integer.parseInt(com.yugabyte.PGProperty.SOCKET_TIMEOUT.getOrDefault(parsed)));
            String mode = parsed.getProperty("sslmode");
            String ssl = parsed.getProperty("ssl");
            if (mode != null || (ssl != null && !"false".equalsIgnoreCase(ssl))) {
                options.setSsl(true);
                if (mode != null) options.setSslMode(com.approok.provider.yugabytedb.SslMode.of(mode));
                options.setSslRootCert(parsed.getProperty("sslrootcert"));
                options.setSslCert(parsed.getProperty("sslcert"));
                options.setSslKey(parsed.getProperty("sslkey"));
                options.setSslFactory(parsed.getProperty("sslfactory"));
                options.setSslHostNameVerifier(parsed.getProperty("sslhostnameverifier"));
                options.setSslPasswordCallback(parsed.getProperty("sslpasswordcallback"));
                options.setSslPassword(parsed.getProperty("sslpassword"));
            }
            return options;
        }

        /**
         * Builds Oracle connection settings for the active test target.
         *
         * @param pooled whether the Oracle URL should request a pooled server connection
         * @return the options for the selected Oracle connection mode
         */
        OracleConnectionOptions oracleOptions(boolean pooled) {
            var options = new OracleConnectionOptions().setUser(user).setPassword(password);
            options.setConnectionURL(url);
            options.setConfigurationProperties(properties());
            options.setUseOraclePooledConnection(pooled);
            return options;
        }

        /**
         * Builds typed Oracle connection settings from the active test URL.
         *
         * @param pooled whether the Oracle URL should request a pooled server connection
         * @return the typed Oracle endpoint and credentials
         */
        OracleConnectionOptions oracleEasyConnectOptions(boolean pooled) {
            var endpoint = ORACLE_EASY_CONNECT.matcher(url);
            if (!endpoint.matches()) return null;
            var options = oracleOptions(pooled);
            options.setConnectionURL(null);
            options.setHost(endpoint.group(1));
            options.setPort(Integer.parseInt(endpoint.group(2)));
            options.setServiceName(endpoint.group(3));
            options.setDriverType("thin");
            return options;
        }

        /**
         * Builds MySQL connection settings for the active test target.
         *
         * @return the options to pass to a MySQL provider
         */
        MySQLConnectionOptions mysqlOptions() {
            var host = ConnectionUrl.getConnectionUrlInstance(url, properties()).getMainHost();
            MySQLConnectionOptions options = new MySQLConnectionOptions()
                    .setHost(host.getHost())
                    .setPort(host.getPort())
                    .setDatabase(URLEncoder.encode(host.getDatabase(), StandardCharsets.UTF_8))
                    .setUser(host.getUser())
                    .setPassword(host.getPassword());
            options.getConfigurationProperties().putAll(host.exposeAsProperties());
            return options;
        }

        /**
         * Builds PostgreSQL connection settings for the active test target.
         *
         * @return the options to pass to a PostgreSQL provider
         */
        PgSQLConnectionOptions postgresqlOptions() {
            Properties parsed = Objects.requireNonNull(org.postgresql.Driver.parseURL(url, properties()),
                    "Invalid PostgreSQL test JDBC URL");
            String[] hosts = PGProperty.PG_HOST.getOrDefault(parsed).split(",");
            String[] ports = PGProperty.PG_PORT.getOrDefault(parsed).split(",");
            int last = hosts.length - 1;
            // buildURL appends the last port. Keep earlier host/port pairs for multi-host fixtures.
            StringJoiner hostList = new StringJoiner(",");
            for (int i = 0; i < last; i++) {
                hostList.add(hosts[i] + ":" + ports[i]);
            }
            hostList.add(hosts[last]);
            PgSQLConnectionOptions options = new PgSQLConnectionOptions()
                    .setHost(hostList.toString())
                    .setPort(Integer.parseInt(ports[last]))
                    .setDatabase(URLCoder.encode(PGProperty.PG_DBNAME.getOrDefault(parsed)))
                    .setUser(PGProperty.USER.getOrDefault(parsed))
                    .setPassword(PGProperty.PASSWORD.getOrDefault(parsed));
            options.setConfigurationProperties(parsed);
            return options;
        }

        /**
         * Builds SQL Server connection settings for the active test target.
         *
         * @return the options to pass to a SQL Server provider
         * @throws java.sql.SQLException if the JDBC test URL cannot be read
         */
        MsSQLConnectionOptions mssqlOptions() throws SQLException {
            var driver = new SQLServerDriver();
            var defaults = new HashMap<String, String>();
            for (var property : driver.getPropertyInfo("jdbc:sqlserver://", null)) {
                defaults.put(property.name, property.value);
            }
            var resolved = new Properties();
            for (var property : driver.getPropertyInfo(url, properties())) {
                if (property.value != null && !Objects.equals(defaults.get(property.name), property.value)) {
                    resolved.setProperty(property.name, property.value);
                }
            }
            var options = new MsSQLConnectionOptions()
                    .setDatabase(resolved.getProperty("databaseName"))
                    .setUser(user)
                    .setPassword(password);
            resolved.remove("user");
            options.setServerName(resolved.getProperty("serverName", "localhost"));
            options.setLoginTimeout(-1);
            options.setConfigurationProperties(resolved);
            return options;
        }

        /**
         * Builds MariaDB connection settings for the active test target.
         *
         * @param typed whether to set endpoint fields instead of passing the JDBC URL
         * @return the options to pass to a MariaDB provider
         */
        MariaDbConnectionOptions mariaDbOptions(boolean typed) {
            var options = new MariaDbConnectionOptions().setUser(user).setPassword(password);
            Properties configuration = properties();
            if (typed) {
                URI endpoint = URI.create(url.substring("jdbc:".length()));
                options.setHost(endpoint.getHost());
                if (endpoint.getPort() != -1) options.setPort(endpoint.getPort());
                options.setDatabase(endpoint.getPath().substring(1));
                String query = endpoint.getRawQuery();
                if (query != null) {
                    for (String parameter : query.split("&")) {
                        String[] parts = parameter.split("=", 2);
                        if (parts.length == 2) {
                            configuration.setProperty(URLDecoder.decode(parts[0], StandardCharsets.UTF_8),
                                    URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
                        }
                    }
                }
            } else {
                options.setConnectionURL(url);
            }
            options.setConfigurationProperties(configuration);
            return options;
        }

        /**
         * {@return the configured MariaDB TLS CA setting, or {@code null} for a container fixture
         * or when unset}
         */
        String mariaDbTlsCa() {
            return container == null ? SETTINGS.environment("MARIADB_TLS_CA") : null;
        }

        /** Adds bounded connection/read deadlines and disables Yugabyte discovery behind Docker NAT. */
        private Properties properties() {
            Properties properties = new Properties();
            properties.setProperty("user", user);
            properties.setProperty("password", password);
            switch (engine) {
                case MYSQL, MARIADB -> {
                    properties.setProperty("connectTimeout", "10000");
                    properties.setProperty("socketTimeout", "30000");
                    if (engine == MARIADB && mariaDbTlsCa() != null) {
                        properties.setProperty("serverSslCert", mariaDbTlsCa());
                        properties.setProperty("fallbackToSystemTrustStore", "false");
                    }
                }
                case POSTGRESQL, YUGABYTEDB -> {
                    properties.setProperty("connectTimeout", "10");
                    properties.setProperty("socketTimeout", "30");
                    if (engine == YUGABYTEDB) properties.setProperty("load-balance", "false");
                }
                case MSSQL -> {
                    properties.setProperty("loginTimeout", "10");
                    properties.setProperty("socketTimeout", "30000");
                }
                case ORACLE -> {
                    properties.setProperty("oracle.net.CONNECT_TIMEOUT", "10000");
                    properties.setProperty("oracle.jdbc.ReadTimeout", "30000");
                }
            }
            return properties;
        }

        /**
         * Constructs the production adapter and its production connection pool with capacity one.
         *
         * @param oraclePooled whether oracle pooled is enabled
         * @return the provider result
         */
        SQLProvider provider(boolean oraclePooled) {
            SQLConnectionOptions options = switch (engine) {
                case MYSQL -> new MySQLConnectionOptions();
                case MARIADB -> new MariaDbConnectionOptions();
                case POSTGRESQL -> new PgSQLConnectionOptions();
                case MSSQL -> new MsSQLConnectionOptions();
                case ORACLE -> {
                    OracleConnectionOptions oracle = new OracleConnectionOptions();
                    oracle.setUseOraclePooledConnection(oraclePooled);
                    yield oracle;
                }
                case YUGABYTEDB -> {
                    YgSQLConnectionOptions yugabyte = new YgSQLConnectionOptions();
                    yugabyte.setLoadBalance(false);
                    yugabyte.setConnectTimeOut(10);
                    yugabyte.setSocketTimeout(30);
                    yield yugabyte;
                }
            };
            options.setConnectionURL(url);
            options.setUser(user);
            options.setPassword(password);
            options.setConfigurationProperties(properties());
            SQLConnectionPool pool = switch (engine) {
                case MYSQL -> new MySQLConnectionPool(null, options, 1, false);
                case MARIADB -> new MariaDbConnectionPool(null, (MariaDbConnectionOptions) options, 1, false);
                case POSTGRESQL -> new PgSQLConnectionPool(null, options, 1, false);
                case MSSQL -> new MsSQLConnectionPool(null, options, 1, false);
                case ORACLE -> new OracleConnectionPool(null, options, 1, false);
                case YUGABYTEDB -> new YgSQLConnectionPool(null, options, 1, false);
            };
            SQLProvider provider = switch (engine) {
                case MYSQL -> new MySQLProvider();
                case MARIADB -> new MariaDbProvider();
                case POSTGRESQL -> new PgSQLProvider();
                case MSSQL -> new MsSQLProvider();
                case ORACLE -> new OracleProvider();
                case YUGABYTEDB -> new YgSQLProvider();
            };
            provider.setConnectionPool(pool);
            provider.setDefaultColumnLetterCase(LetterCaseType.LOWER);
            provider.setTransactionOptions(new TransactionOptions().setAcquireTimeoutMillis(10_000)
                    .setTimeoutMillis(45_000).setIdleTimeoutMillis(20_000).setCleanupTimeoutMillis(10_000));
            return provider;
        }

        /** Stops only containers created by this fixture; external servers remain caller-owned. */
        @Override public void close() { if (container != null) container.close(); }
    }
}
