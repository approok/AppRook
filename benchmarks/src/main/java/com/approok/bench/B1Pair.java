package com.approok.bench;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Offline inputs for a driver and one echo worker on IPv4 loopback. No sockets or TLS stores. */
final class B1Pair {
    static final String HOST = "127.0.0.1";

    record Member(String name, String identityUri, int discoveryPort, int nodePort) {
        String discoveryAddress() {
            return HOST + ":" + discoveryPort;
        }
    }

    final String clusterId;
    final Member driver;
    final Member worker;
    final List<String> driverOptions;

    private B1Pair(Map<String, String> input) {
        require(input, "securityProfile", "Production");
        require(input, "discoveryType", "TCP");
        require(input, "discoveryTls", "mTLS");
        require(input, "nodeTls", "mTLS");
        require(input, "host", HOST);
        clusterId = uuid(input, "clusterId");
        driver = member(input, "driver");
        worker = member(input, "worker");
        if (driver.identityUri().equals(worker.identityUri())) {
            throw new IllegalArgumentException("Driver and worker need distinct member identities");
        }
        if (Set.copyOf(List.of(driver.discoveryPort(), driver.nodePort(),
                worker.discoveryPort(), worker.nodePort())).size() != 4) {
            throw new IllegalArgumentException("B1 pair needs four distinct loopback ports");
        }

        // Keep the first comparison on the normal EventBus lookup path at concurrency one.
        require(input, "route", "lookup");
        require(input, "verify-echo", "true");
        require(input, "inflight", "1");
        require(input, "rate", "0");
        driverOptions = List.of("--route=lookup", "--verify-echo=true", "--inflight=1", "--rate=0",
                option(input, "payload-bytes"), option(input, "warmup-s"), option(input, "duration-s"),
                option(input, "timeout-ms"), option(input, "context-threads"), option(input, "worker-threads"));
        if (!input.isEmpty()) throw new IllegalArgumentException("Unexpected B1 pair setting");
    }

    static B1Pair read(Path file) throws IOException {
        return parse(Files.readAllLines(file));
    }

    // A deliberately small key=value format. Reject duplicates and never print supplied values.
    static B1Pair parse(List<String> lines) {
        Map<String, String> input = new HashMap<>();
        for (String line : lines) {
            String s = line.strip();
            if (s.isEmpty() || s.startsWith("#")) continue;
            int eq = s.indexOf('=');
            if (eq <= 0 || eq != s.lastIndexOf('=') || eq == s.length() - 1 ||
                    input.putIfAbsent(s.substring(0, eq), s.substring(eq + 1)) != null) {
                throw new IllegalArgumentException("Invalid or duplicate B1 pair setting");
            }
        }
        return new B1Pair(input);
    }

    private Member member(Map<String, String> input, String name) {
        String id = uuid(input, name + ".memberId");
        String uri = "urn:approok:cluster:" + clusterId + ":member:" + id;
        return new Member(name, uri, positive(input, name + ".discoveryPort", 65535),
                positive(input, name + ".nodePort", 65535));
    }

    private static void require(Map<String, String> input, String key, String expected) {
        if (!expected.equals(input.remove(key))) throw new IllegalArgumentException(key + " must be " + expected);
    }

    private static String uuid(Map<String, String> input, String key) {
        String value = input.remove(key);
        if (value != null && value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
                && UUID.fromString(value).toString().equals(value)) return value;
        throw new IllegalArgumentException(key + " requires a canonical lowercase UUID");
    }

    private static String option(Map<String, String> input, String name) {
        return "--" + name + "=" + positive(input, name, Integer.MAX_VALUE);
    }

    private static int positive(Map<String, String> input, String key, int max) {
        String value = input.remove(key);
        if (value != null && value.matches("[1-9][0-9]{0,9}")) {
            long n = Long.parseLong(value);
            if (n <= max) return (int) n;
        }
        throw new IllegalArgumentException(key + " requires a positive integer up to " + max);
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 1) throw new IllegalArgumentException("Expected one B1 pair input file");
        read(Path.of(args[0]));
        System.out.println("B1 pair inputs valid. No listeners, TLS sessions or benchmark started.");
    }
}
