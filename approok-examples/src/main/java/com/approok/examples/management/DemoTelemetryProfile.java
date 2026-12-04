package com.approok.examples.management;

import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TelemetryConfig;
import com.approok.core.telemetry.TrendConfig;

/** Supplies history settings scoped to a newly created reference-cluster run. */
final class DemoTelemetryProfile {
    static final String ENV = "APPROOK_DEMO_TELEMETRY_CONFIG";
    private static final int MIB = 1024 * 1024;

    private DemoTelemetryProfile() {}

    static String resolve(Path run, String override) throws IOException {
        if (override != null) return override;
        Path keyFile = run.resolve("gateway-unique-ip.key");
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        try { DemoManagement.writePrivate(keyFile, key); }
        finally { Arrays.fill(key, (byte) 0); }

        var budgets = List.of(16 * MIB, 16 * MIB, 24 * MIB);
        var tiers = new JsonArray();
        for (int i = 0; i < TrendConfig.DEFAULT_TIERS.size(); i++) {
            var tier = TrendConfig.DEFAULT_TIERS.get(i);
            tiers.add(new JsonObject().put("resolutionSeconds", tier.resolutionSeconds())
                    .put("retentionSeconds", tier.retentionSeconds()).put("maxBytes", budgets.get(i)));
        }
        return new JsonObject().put("schemaVersion", TelemetryConfig.VERSION)
                .put("nodeResources", new JsonObject().put("jvmEnabled", true).put("environmentEnabled", true).put("sampleIntervalMs", 3000))
                .put("resourceHistory", new JsonObject().put("enabled", true).put("directory", run.resolve("node-resource-history").toString())
                        .put("gc", new JsonObject().put("enabled", true))
                        .put("tcpListenerDetails", new JsonObject().put("enabled", true))
                        .put("pollIntervalMs", 1500).put("tiers", new JsonArray("""
                              [{"resolutionSeconds":5,"retentionSeconds":21600},
                               {"resolutionSeconds":15,"retentionSeconds":86400},
                               {"resolutionSeconds":60,"retentionSeconds":604800}]
                              """)))
                .put("trends", new JsonObject().put("enabled", true).put("directory", run.resolve("traffic-trends").toString())
                        .put("maxDiskBytes", 64 * MIB).put("tiers", tiers))
                .put("infrastructureHistory", new JsonObject().put("queuesEnabled", true).put("cachesEnabled", true)
                        .put("cacheRatesEnabled", true).put("queueRatesEnabled", true).put("queueWorkerHistoryEnabled", true)
                        .put("producerHistoryEnabled", true).put("sampleIntervalMs", 1000)
                        .put("storage", new JsonObject().put("enabled", true).put("directory", run.resolve("infrastructure-history").toString())
                                .put("pollIntervalMs", 1500).put("tiers", new JsonArray("""
                                      [{"resolutionSeconds":5,"retentionSeconds":21600},
                                       {"resolutionSeconds":15,"retentionSeconds":86400},
                                       {"resolutionSeconds":60,"retentionSeconds":604800}]
                                      """))))
                .put("performance", new JsonObject().put("httpEnabled", true).put("eventBusEnabled", true).put("maxPendingBuckets", 32)
                        .put("resources", new JsonObject().put("httpEnabled", true).put("eventBusEnabled", true))
                        .put("storage", new JsonObject().put("enabled", true).put("directory", run.resolve("traffic-performance").toString())
                                .put("maxDiskBytes", 64 * MIB).put("allowedLatenessSeconds", 60).put("tiers", new JsonArray("""
                                      [{"resolutionSeconds":5,"retentionSeconds":21600,"maxBytes":16777216},
                                       {"resolutionSeconds":15,"retentionSeconds":86400,"maxBytes":16777216},
                                       {"resolutionSeconds":60,"retentionSeconds":604800,"maxBytes":25165824}]
                                      """))))
                .put("gatewayUniqueIp", new JsonObject().put("dailyEnabled", true).put("monthlyEnabled", true)
                        .put("keyFile", keyFile.toString()).put("directory", run.resolve("gateway-unique-ip").toString())
                        .put("pollIntervalMs", 2_000)).encode();
    }
}
