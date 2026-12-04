package com.approok.management;

import org.junit.jupiter.api.Test;

import com.approok.core.app.AppRookConfig;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ManagementConfigTest {
    @Test
    void managementDefaultsToTheLocalInterfaceAndDocumentedApiEndpoint() {
        var config = new ManagementConfig();
        assertEquals("127.0.0.1", config.getManagementHost());
        assertEquals(9990, config.getManagementPort());
        assertEquals("/mgt", config.getApiRootPath());
        assertEquals("management/user.wli", config.getUserFile());
    }

    @Test
    void telemetryRetentionHasBoundedDefaultsAndReadsPositiveOverrides() {
        var defaults = new ManagementConfig();
        assertEquals(86_400_000, defaults.getTelemetryRetentionMs());
        assertEquals(10_000, defaults.getTelemetryMaxRecords());

        var configured = Json.decodeValue("""
                {"telemetryRetentionMs": 5000, "telemetryMaxRecords": 12}
                """, ManagementConfig.class);
        assertEquals(5000, configured.getTelemetryRetentionMs());
        assertEquals(12, configured.getTelemetryMaxRecords());
        assertThrows(IllegalArgumentException.class, () -> configured.setTelemetryRetentionMs(0));
        assertThrows(IllegalArgumentException.class, () -> configured.setTelemetryMaxRecords(-1));
    }

    @Test
    void byteLimitIsOptInAndLegacyRetentionValuesStillApply() {
        var legacy = new ManagementConfig();
        legacy.setTelemetryRetentionMs(8000);
        legacy.setTelemetryMaxRecords(23);
        var runtime = AppRookConfig.of(new JsonObject("""
                {"telemetryConfig":{"schemaVersion":1,"events":{"maxRecords":12}}}
                """));

        var inherited = TelemetryRetention.resolve(runtime, legacy);
        assertEquals(8000, inherited.retentionMs());
        assertEquals(12, inherited.maxRecords());
        assertFalse(inherited.hasByteLimit());
        assertEquals(new TelemetryRetention(8000, 23, Long.MAX_VALUE), TelemetryRetention.resolve(null, legacy));
    }
}
