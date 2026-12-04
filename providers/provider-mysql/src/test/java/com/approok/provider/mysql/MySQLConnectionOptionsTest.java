package com.approok.provider.mysql;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.List;
import java.util.Properties;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MySQLConnectionOptionsTest {
    @Test
    void buildsJdbcUrlAndSetsTlsModeAndTimeoutProperties() {
        var options = new MySQLConnectionOptions().setHost("database.example.invalid")
                .setPort(3307).setDatabase("inventory").setSslMode(SslMode.VERIFY_IDENTITY);
        options.setConnectTimeOut(2500);
        options.buildURL();

        assertEquals("jdbc:mysql://database.example.invalid:3307/inventory", options.getConnectionURL());
        assertEquals("VERIFY_IDENTITY", options.getConfigurationProperties().getProperty("sslMode"));
        assertEquals("2500", options.getConfigurationProperties().getProperty("connectTimeout"));
    }

    @Test
    void explicitModeTakesPrecedenceInEitherSetterOrder() {
        var modernFirst = new MySQLConnectionOptions().setSslMode(SslMode.VERIFY_IDENTITY).setUseSSL(true);
        var legacyFirst = new MySQLConnectionOptions().setUseSSL(true).setSslMode(SslMode.VERIFY_IDENTITY);

        for (var options : List.of(modernFirst, legacyFirst)) {
            options.buildURL();

            assertEquals("VERIFY_IDENTITY", options.getConfigurationProperties().getProperty("sslMode"));
            assertNull(options.getConfigurationProperties().getProperty("useSSL"));
        }
    }

    @Test
    void distinguishesDriverDefaultsFromExplicitDisabling() {
        var options = new MySQLConnectionOptions();
        options.buildURL();

        var properties = options.getConfigurationProperties();
        assertNull(properties.getProperty("sslMode"));
        assertNull(properties.getProperty("useSSL"));

        options.setUseSSL(false).buildURL();
        assertNull(properties.getProperty("sslMode"));
        assertEquals("false", properties.getProperty("useSSL"));

        options.setUseSSL(true).setSslMode(SslMode.DISABLED).buildURL();
        assertEquals("DISABLED", properties.getProperty("sslMode"));
        assertNull(properties.getProperty("useSSL"));
    }

    @Test
    void rebuildRemovesGeneratedKeyStoresWhenModernModeDisablesSsl() {
        var options = new MySQLConnectionOptions().setSslMode(SslMode.REQUIRED)
                .setClientCertificateKeyStoreUrl("file:/client.p12").setClientCertificateKeyStoreType("PKCS12")
                .setClientCertificateKeyStorePassword("client-placeholder")
                .setTrustCertificateKeyStoreUrl("file:/trust.p12").setTrustCertificateKeyStoreType("PKCS12")
                .setTrustCertificateKeyStorePassword("trust-placeholder");
        options.buildURL();

        var properties = options.getConfigurationProperties();
        assertEquals("client-placeholder", properties.getProperty("clientCertificateKeyStorePassword"));
        assertEquals("trust-placeholder", properties.getProperty("trustCertificateKeyStorePassword"));

        options.setSslMode(SslMode.DISABLED).buildURL();

        var fresh = new MySQLConnectionOptions().setSslMode(SslMode.DISABLED);
        fresh.buildURL();
        assertSame(properties, options.getConfigurationProperties());
        assertEquals(fresh.getConfigurationProperties(), properties);
    }

    @Test
    void rebuildTreatsLegacyFalseAsExplicitAndDropsGeneratedKeyStore() {
        var options = new MySQLConnectionOptions().setUseSSL(true)
                .setTrustCertificateKeyStoreUrl("file:/trust.jks");
        options.buildURL();

        var properties = options.getConfigurationProperties();
        assertEquals("true", properties.getProperty("useSSL"));
        assertEquals("file:/trust.jks", properties.getProperty("trustCertificateKeyStoreUrl"));

        options.setUseSSL(false).buildURL();

        var fresh = new MySQLConnectionOptions().setUseSSL(false);
        fresh.buildURL();
        assertEquals(fresh.getConfigurationProperties(), properties);
    }

    @Test
    void rawModeTakesPrecedenceOverLegacyAndCanBeTemporarilyOverridden() {
        var defaults = new Properties();
        defaults.setProperty("sslMode", "VERIFY_CA");
        var properties = new Properties(defaults);
        properties.setProperty("useSSL", "false");
        properties.setProperty("useUnicode", "true");
        properties.setProperty("trustCertificateKeyStoreType", "PKCS12");

        var options = new MySQLConnectionOptions().setUseSSL(true);
        options.setConfigurationProperties(properties);
        options.buildURL();

        assertSame(properties, options.getConfigurationProperties());
        assertEquals("VERIFY_CA", properties.getProperty("sslMode"));
        assertEquals("false", properties.getProperty("useSSL"));
        assertEquals("PKCS12", properties.getProperty("trustCertificateKeyStoreType"));

        options.setSslMode(SslMode.VERIFY_IDENTITY).setTrustCertificateKeyStoreType("JKS").buildURL();
        assertEquals("VERIFY_IDENTITY", properties.getProperty("sslMode"));
        assertEquals("JKS", properties.getProperty("trustCertificateKeyStoreType"));

        options.setSslMode(null).setTrustCertificateKeyStoreType(null).buildURL();
        assertEquals("VERIFY_CA", properties.getProperty("sslMode"));
        assertFalse(properties.containsKey("sslMode"));
        assertEquals("PKCS12", properties.getProperty("trustCertificateKeyStoreType"));
        assertEquals("true", properties.getProperty("useUnicode"));
    }

    @Test
    void appliesOnlyExplicitLegacyFlagsWhenModernModeIsAbsent() {
        var options = new MySQLConnectionOptions().setRequireSSL(true);
        var properties = options.getConfigurationProperties();
        properties.setProperty("verifyServerCertificate", "true");
        options.buildURL();

        assertNull(properties.getProperty("sslMode"));
        assertNull(properties.getProperty("useSSL"));
        assertEquals("true", properties.getProperty("requireSSL"));
        assertEquals("true", properties.getProperty("verifyServerCertificate"));

        options.setVerifyServerCertificate(false).buildURL();
        assertEquals("false", properties.getProperty("verifyServerCertificate"));
    }

    @Test
    void rebuildPreservesCallerEditsToPreviouslyGeneratedProperties() {
        var options = new MySQLConnectionOptions().setSslMode(SslMode.VERIFY_IDENTITY);
        options.buildURL();

        var properties = options.getConfigurationProperties();
        properties.setProperty("sslMode", "VERIFY_CA");
        options.setSslMode(null).buildURL();

        assertEquals("VERIFY_CA", properties.getProperty("sslMode"));
    }

    @Test
    void replacingPropertiesRestoresOverridesOnThePreviousInstance() {
        var original = new Properties();
        original.setProperty("sslMode", "VERIFY_CA");
        var options = new MySQLConnectionOptions().setSslMode(SslMode.VERIFY_IDENTITY);
        options.setConfigurationProperties(original);
        options.buildURL();

        var replacement = new Properties();
        replacement.setProperty("sslMode", "REQUIRED");
        options.setConfigurationProperties(replacement);
        options.setSslMode(null).buildURL();

        assertEquals("VERIFY_CA", original.getProperty("sslMode"));
        assertSame(replacement, options.getConfigurationProperties());
        assertEquals("REQUIRED", replacement.getProperty("sslMode"));
    }

    @Test
    void rebuildRestoresOverriddenPropertiesAfterSerialization() throws IOException, ClassNotFoundException {
        var options = new MySQLConnectionOptions().setSslMode(SslMode.VERIFY_IDENTITY);
        options.getConfigurationProperties().setProperty("sslMode", "VERIFY_CA");
        options.buildURL();

        var buffer = new ByteArrayOutputStream();
        try (var stream = new ObjectOutputStream(buffer)) {
            stream.writeObject(options);
        }

        MySQLConnectionOptions restored;
        try (var stream = new ObjectInputStream(new ByteArrayInputStream(buffer.toByteArray()))) {
            restored = (MySQLConnectionOptions) stream.readObject();
        }

        restored.setSslMode(null).buildURL();
        assertEquals("VERIFY_CA", restored.getConfigurationProperties().getProperty("sslMode"));
    }
}
