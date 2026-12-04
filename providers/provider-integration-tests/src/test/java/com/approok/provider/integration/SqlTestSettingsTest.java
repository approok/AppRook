package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

class SqlTestSettingsTest {
    private final Map<String, String> properties = new HashMap<>();
    private final Map<String, String> environment = new HashMap<>();
    private final SqlTestSettings settings = new SqlTestSettings(properties::get, environment::get);

    @Test
    void modeSupportsLegacyAndAppRookNames() {
        assertEquals("docker", settings.mode());

        properties.put("wilabs.it.mode", "external");
        assertEquals("external", settings.mode());

        properties.put("approok.it.mode", "docker");
        assertEquals("docker", settings.mode());
    }

    @Test
    void sqlServerLicenseRequiresAcceptanceAndHonorsExplicitFalse() {
        assertFalse(settings.acceptsMssqlLicense());

        properties.put("wilabs.it.acceptMssqlLicense", "true");
        assertTrue(settings.acceptsMssqlLicense());

        properties.put("approok.it.acceptMssqlLicense", "false");
        assertFalse(settings.acceptsMssqlLicense());

        properties.remove("wilabs.it.acceptMssqlLicense");
        properties.put("approok.it.acceptMssqlLicense", "true");
        assertTrue(settings.acceptsMssqlLicense());
    }

    @Test
    void environmentUsesTheDefinedAppRookValueEvenForAnEmptyPassword() {
        assertNull(settings.environment("MYSQL_PASSWORD"));

        environment.put("WILABS_IT_MYSQL_PASSWORD", "fixture-password");
        assertEquals("fixture-password", settings.environment("MYSQL_PASSWORD"));

        environment.put("APPROOK_IT_MYSQL_PASSWORD", "");
        assertEquals("", settings.environment("MYSQL_PASSWORD"));

        environment.put("APPROOK_IT_MARIADB_TLS_CA", "fixture-ca.pem");
        assertEquals("fixture-ca.pem", settings.environment("MARIADB_TLS_CA"));
    }

    @Test
    void imagesPreferAppRookNamesThenSystemPropertiesWithinEachNamespace() {
        assertEquals("mysql:default", settings.image("MYSQL", "mysql:default"));

        environment.put("WILABS_IT_MYSQL_IMAGE", "mysql:legacy-env");
        assertEquals("mysql:legacy-env", settings.image("MYSQL", "mysql:default"));

        properties.put("wilabs.it.mysql.image", "mysql:legacy-property");
        environment.put("APPROOK_IT_MYSQL_IMAGE", " ");
        assertEquals("mysql:legacy-property", settings.image("MYSQL", "mysql:default"));

        environment.put("APPROOK_IT_MYSQL_IMAGE", "mysql:approok-env");
        assertEquals("mysql:approok-env", settings.image("MYSQL", "mysql:default"));

        properties.put("approok.it.mysql.image", "mysql:approok-property");
        assertEquals("mysql:approok-property", settings.image("MYSQL", "mysql:default"));
    }
}
