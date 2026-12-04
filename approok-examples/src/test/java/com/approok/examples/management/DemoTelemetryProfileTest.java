package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TelemetryConfig;

class DemoTelemetryProfileTest {
    @Test
    void defaultHistoryUsesOnlyTheNewRunDirectory(@TempDir Path run) throws Exception {
        String json = DemoTelemetryProfile.resolve(run, null);
        var settings = TelemetryConfig.of(new JsonObject(json));
        assertTrue(settings.trends().enabled());
        assertArrayEquals(new int[] {60, 900, 3600}, settings.trends().tiers().stream().mapToInt(tier -> tier.resolutionSeconds()).toArray());
        assertEquals(run.resolve("traffic-trends"), Path.of(settings.trends().directory()));
        assertTrue(settings.infrastructureHistory().queuesEnabled() && settings.infrastructureHistory().cachesEnabled());
        assertEquals(run.resolve("infrastructure-history"), Path.of(settings.infrastructureHistory().storage().directory()));
        assertTrue(settings.performance().httpEnabled() && settings.performance().eventBusEnabled());
        assertEquals(run.resolve("traffic-performance"), Path.of(settings.performance().storage().directory()));
        var resources = settings.resourceHistory();
        assertTrue(resources.enabled());
        assertTrue(resources.gc().enabled());
        assertTrue(settings.nodeResources().jvmEnabled() && settings.nodeResources().environmentEnabled());
        assertEquals(run.resolve("node-resource-history"), Path.of(resources.directory()));
        assertArrayEquals(new int[] {5, 15, 60}, resources.tiers().stream().mapToInt(tier -> tier.resolutionSeconds()).toArray());
        var unique = settings.gatewayUniqueIp();
        assertTrue(unique.dailyEnabled() && unique.monthlyEnabled());
        assertEquals(run.resolve("gateway-unique-ip"), Path.of(unique.directory()));
        Path key = Path.of(unique.keyFile());
        assertEquals(run.resolve("gateway-unique-ip.key"), key);
        assertEquals(32, Files.size(key));
        if (Files.getFileAttributeView(key, PosixFileAttributeView.class) != null) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(key));
        }
    }

    @Test
    void explicitAndEmptyOverridesFollowTheExistingPath(@TempDir Path run) throws Exception {
        for (String override : new String[] { "", "{\"schemaVersion\":1,\"liveTraffic\":{}}" }) {
            assertEquals(override, DemoTelemetryProfile.resolve(run, override));
        }
        assertFalse(Files.exists(run.resolve("gateway-unique-ip.key")));
    }
}
