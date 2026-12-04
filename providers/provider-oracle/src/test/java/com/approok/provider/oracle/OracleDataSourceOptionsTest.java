package com.approok.provider.oracle;

import oracle.jdbc.datasource.impl.OracleDataSource;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OracleDataSourceOptionsTest {
    @Test
    void passesExplicitJdbcUrlToTheDataSourceWithoutConnecting() throws Exception {
        String url = "jdbc:oracle:thin:@//database.example.invalid:1521/inventory";
        var options = new OracleConnectionOptions();
        options.setConnectionURL(url);
        options.setConfigurationProperties(new Properties());
        SQLException boundary = new SQLException("fixture stops before network acquisition");
        OracleDataSource dataSource = new OracleDataSource() {
            @Override public Connection getConnection() throws SQLException {
                throw boundary;
            }
        };
        try (var pool = new OracleConnectionPool(null, options, 1, false) {
            @Override protected OracleDataSource createDataSource(boolean pooled) {
                assertFalse(pooled);
                return dataSource;
            }
        }) {
            assertSame(boundary, assertThrows(SQLException.class, pool::createConnection));
            assertEquals(url, dataSource.getURL());
        }
    }
}
