package com.approok.provider.postgresql;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Properties;

import static org.junit.jupiter.api.Assertions.*;

class PgSQLConnectionOptionsTest {
    @Test
    void buildsJdbcUrlAndPassesExplicitTimeouts() throws Exception {
        var options = new PgSQLConnectionOptions().setHost("database.example.invalid")
                .setPort(5444).setDatabase("inventory");
        options.setConnectTimeOut(4);
        options.setSocketTimeout(9);
        options.buildURL();

        assertEquals("jdbc:postgresql://database.example.invalid:5444/inventory", options.getConnectionURL());
        assertEquals("4", options.getConfigurationProperties().getProperty("connectTimeout"));
        assertEquals("9", options.getConfigurationProperties().getProperty("socketTimeout"));
    }

    @ParameterizedTest
    @CsvSource({"VERIFY_FULL, verify-full", "VERIFY_CA, verify-ca"})
    void writesVerificationSettingsWithoutFactoryOrClientCertificate(SslMode mode, String expectedMode) {
        var options = new PgSQLConnectionOptions();
        options.setSsl(true);
        options.setSslMode(mode);
        options.setSslRootCert("test-root.crt");
        options.setSslHostNameVerifier("org.postgresql.ssl.PGjdbcHostnameVerifier");

        options.buildURL();

        Properties properties = options.getConfigurationProperties();
        assertEquals("true", properties.getProperty("ssl"));
        assertEquals(expectedMode, properties.getProperty("sslmode"));
        assertEquals("test-root.crt", properties.getProperty("sslrootcert"));
        assertEquals("org.postgresql.ssl.PGjdbcHostnameVerifier", properties.getProperty("sslhostnameverifier"));
        assertNull(properties.getProperty("sslfactory"));
        assertNull(properties.getProperty("sslcert"));
        assertNull(properties.getProperty("sslkey"));
    }

    @Test
    void writesClientCertificateSettingsWithoutExplicitMode() {
        var options = new PgSQLConnectionOptions();
        options.setSsl(true);
        options.setSslFactory("org.postgresql.ssl.LibPQFactory");
        options.setSslCert("test-client.crt");
        options.setSslKey("test-client.pk8");

        options.buildURL();

        Properties properties = options.getConfigurationProperties();
        assertEquals("org.postgresql.ssl.LibPQFactory", properties.getProperty("sslfactory"));
        assertEquals("test-client.crt", properties.getProperty("sslcert"));
        assertEquals("test-client.pk8", properties.getProperty("sslkey"));
        assertNull(properties.getProperty("sslmode"));
    }

    @Test
    void explicitModeOverridesDriverPropertyAndUnspecifiedSettingsArePreserved() {
        var options = new PgSQLConnectionOptions();
        Properties properties = new Properties();
        properties.setProperty("sslmode", "verify-ca");
        properties.setProperty("sslrootcert", "configured-root.crt");
        properties.setProperty("ApplicationName", "test-application");
        options.setConfigurationProperties(properties);
        options.setSsl(true);
        options.setSslMode(SslMode.VERIFY_FULL);

        options.buildURL();

        assertSame(properties, options.getConfigurationProperties());
        assertEquals("verify-full", properties.getProperty("sslmode"));
        assertEquals("configured-root.crt", properties.getProperty("sslrootcert"));
        assertEquals("test-application", properties.getProperty("ApplicationName"));
    }
}
