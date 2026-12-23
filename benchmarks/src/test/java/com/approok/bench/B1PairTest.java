package com.approok.bench;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class B1PairTest {
    private static final Path EXAMPLE = Path.of("b1-pair.example.properties");

    @Test
    void twoLocalMembersHaveDistinctIdentitiesAndUseTheB1DriverOptions() throws IOException {
        B1Pair pair = B1Pair.read(EXAMPLE);
        String prefix = "urn:approok:cluster:" + pair.clusterId + ":member:";
        assertTrue(pair.driver.identityUri().startsWith(prefix));
        assertTrue(pair.worker.identityUri().startsWith(prefix));
        assertNotEquals(pair.driver.identityUri(), pair.worker.identityUri());
        assertEquals("127.0.0.1:45301", pair.driver.discoveryAddress());
        assertEquals("127.0.0.1:45302", pair.worker.discoveryAddress());
        assertEquals(44301, pair.driver.nodePort());
        assertEquals(44302, pair.worker.nodePort());

        Args args = new Args(pair.driverOptions.toArray(String[]::new), 0);
        assertEquals("lookup", args.str("route"));
        assertTrue(args.bool("verify-echo", false));
        assertEquals(1, args.integer("inflight", -1));
        assertEquals(0L, args.lng("rate", -1));
        assertEquals(64, args.integer("payload-bytes", -1));
        assertEquals(10, args.integer("warmup-s", -1));
        assertEquals(30, args.integer("duration-s", -1));
        assertEquals(3000, args.integer("timeout-ms", -1));
        assertEquals(2, args.integer("context-threads", -1));
        assertEquals(2, args.integer("worker-threads", -1));
        args.rejectUnknown();
    }

    @Test
    void rejectsAnIncompleteOrExtendedTopology() throws IOException {
        List<String> original = Files.readAllLines(EXAMPLE);
        for (String line : original) {
            if (!line.contains("=")) continue;
            var missing = new ArrayList<>(original);
            missing.remove(line);
            assertThrows(IllegalArgumentException.class, () -> B1Pair.parse(missing));
            var duplicate = new ArrayList<>(original);
            duplicate.add(line);
            assertThrows(IllegalArgumentException.class, () -> B1Pair.parse(duplicate));
        }
        var extended = new ArrayList<>(original);
        extended.add("third.nodePort=44303");
        assertThrows(IllegalArgumentException.class, () -> B1Pair.parse(extended));
    }

    @Test
    void rejectsMisconfiguredMembersAndInvalidMeasurementValues() throws IOException {
        List<String> original = Files.readAllLines(EXAMPLE);
        Map<String, String> invalid = Map.ofEntries(
                Map.entry("clusterId", "8A823FE3-1515-4C3D-9206-F7A28FA1098B"),
                Map.entry("worker.memberId", "e68c1c51-e61d-438c-b6c4-aab39dbb93d7"),
                Map.entry("driver.memberId", "1-2-3-4-5"),
                Map.entry("driver.nodePort", "45302"), Map.entry("worker.nodePort", "65536"),
                Map.entry("driver.discoveryPort", "0"), Map.entry("worker.discoveryPort", "45301..45302"),
                Map.entry("host", "0.0.0.0"), Map.entry("securityProfile", "Development"),
                Map.entry("discoveryType", "HTTP"), Map.entry("nodeTls", "off"),
                Map.entry("discoveryTls", "off"), Map.entry("route", "local"),
                Map.entry("verify-echo", "false"), Map.entry("inflight", "2"), Map.entry("rate", "20"),
                Map.entry("payload-bytes", "-1"), Map.entry("duration-s", "2147483648"),
                Map.entry("warmup-s", "0"), Map.entry("timeout-ms", "0"),
                Map.entry("context-threads", "1.5"), Map.entry("worker-threads", "two"));
        invalid.forEach((name, value) -> {
            var lines = original.stream()
                    .map(s -> s.startsWith(name + "=") ? name + "=" + value : s).toList();
            assertThrows(IllegalArgumentException.class, () -> B1Pair.parse(lines), name);
        });
    }

    @Test
    void rejectedInputsAreNotPrintedInErrors() throws IOException {
        var lines = new ArrayList<>(Files.readAllLines(EXAMPLE));
        lines.add("unrecognized=synthetic-marker");
        var failure = assertThrows(IllegalArgumentException.class, () -> B1Pair.parse(lines));
        assertFalse(failure.getMessage().contains("synthetic-marker"));
    }
}
