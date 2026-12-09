package com.approok.bench;

import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import org.HdrHistogram.Histogram;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/** Writes one JSON result per run: parameters, environment, metrics and the raw histogram. */
final class Report {
    static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private Report() {
    }

    static Map<String, Object> environment() {
        Map<String, Object> o = new LinkedHashMap<>();
        var rt = Runtime.getRuntime();
        o.put("timestamp", Instant.now().toString());
        try {
            o.put("hostname", InetAddress.getLocalHost().getHostName());
        } catch (Exception e) {
            o.put("hostname", "unknown");
        }
        o.put("javaVersion", System.getProperty("java.vm.version"));
        o.put("javaVendor", System.getProperty("java.vm.vendor"));
        o.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch"));
        o.put("availableProcessors", rt.availableProcessors());
        o.put("maxHeapBytes", rt.maxMemory());
        o.put("jvmArgs", String.join(" ", ManagementFactory.getRuntimeMXBean().getInputArguments()));
        String commit = System.getenv("APPROOK_BENCH_COMMIT");
        o.put("approokCommit", commit == null ? "unknown" : commit);
        o.put("approokVersion", Report.class.getPackage().getImplementationVersion());
        return o;
    }

    static Map<String, Object> params(Map<String, String> used) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.putAll(used);
        return o;
    }

    /** Latency summary in microseconds plus a base64 compressed histogram that {@code merge} can combine. */
    static Map<String, Object> latency(Histogram h) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("unit", "us");
        o.put("count", h.getTotalCount());
        o.put("min", h.getMinValue() / 1000.0);
        o.put("mean", h.getMean() / 1000.0);
        o.put("p50", h.getValueAtPercentile(50) / 1000.0);
        o.put("p90", h.getValueAtPercentile(90) / 1000.0);
        o.put("p99", h.getValueAtPercentile(99) / 1000.0);
        o.put("p999", h.getValueAtPercentile(99.9) / 1000.0);
        o.put("max", h.getMaxValue() / 1000.0);
        ByteBuffer buf = ByteBuffer.allocate(h.getNeededByteBufferCapacity());
        int len = h.encodeIntoCompressedByteBuffer(buf);
        o.put("histogramNanosBase64", Base64.getEncoder().encodeToString(java.util.Arrays.copyOf(buf.array(), len)));
        return o;
    }

    static Histogram decode(String b64) throws Exception {
        return Histogram.decodeFromCompressedByteBuffer(ByteBuffer.wrap(Base64.getDecoder().decode(b64)), 0);
    }

    static Path write(String dir, String prefix, Map<String, Object> result) throws Exception {
        Path d = Path.of(dir);
        Files.createDirectories(d);
        Path p = d.resolve(prefix + "-" + Instant.now().toString().replace(':', '-') + ".json");
        Files.writeString(p, JSON.writeValueAsString(result));
        return p;
    }
}
