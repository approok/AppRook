package com.approok.log;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.LongAdder;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.type.LogLevel;
import com.approok.core.utils.HttpResponseBodyLimits;
import com.approok.log.config.OtlpLogConfig;

/** Best-effort log side output. The receiver snapshots bounded copies for the export worker. */
final class OtlpLogExporter implements AutoCloseable {
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final int BATCH_SIZE = 128;
    private static final int MAX_POLICY_MESSAGE_LENGTH = 4_096;
    private static final Instant MAX_TIMESTAMP = Instant.EPOCH.plusNanos(Long.MAX_VALUE);
    private static final HttpResponse.BodyHandler<String> RESPONSE =
            HttpResponseBodyLimits.limiting(HttpResponse.BodyHandlers.ofString(), 64 * 1024);
    private final OtlpLogConfig config;
    private final LoggerApplicationSpi spi;
    private final HttpClient client;
    private final ScheduledExecutorService worker;
    private final ArrayBlockingQueue<LogExportRecord> pending = new ArrayBlockingQueue<>(1_024);
    private final LongAdder accepted = new LongAdder();
    private final LongAdder dropped = new LongAdder();

    OtlpLogExporter(OtlpLogConfig config, LoggerApplicationSpi spi) {
        this.config = config;
        this.spi = spi;
        client = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
        worker = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("approok-otlp-logs").factory());
        worker.scheduleWithFixedDelay(this::sendBatch, 250, 250, TimeUnit.MILLISECONDS);
    }

    String oauthProducerService(String clientId) {
        return config.oauthClientServiceNames().get(clientId);
    }

    void offer(Log log) {
        offer(log, null);
    }

    void offer(Log log, String producerService) {
        if (log.getLogLevel() == LogLevel.AUDIT || worker.isShutdown()) return;

        Instant time = log.getInstant();
        if (time.isBefore(Instant.EPOCH) || time.isAfter(MAX_TIMESTAMP)) {
            dropped.increment();
            return;
        }

        String message = log.getMessage();
        if (message != null && (message.length() > MAX_POLICY_MESSAGE_LENGTH ||
                (spi == null && approvedEventName(message) == null))) {
            message = null;
        }
        String serviceName = producerService == null ? config.serviceName() : producerService;
        var record = new LogExportRecord(time, log.getLogLevel(), message, log.getTraceparent(), serviceName);
        if (!pending.offer(record) || (worker.isShutdown() && pending.remove(record))) dropped.increment();
    }

    private void sendBatch() {
        var batch = new ArrayList<LogExportRecord>(BATCH_SIZE);
        pending.drainTo(batch, BATCH_SIZE);
        if (batch.isEmpty()) return;
        var recordsByService = prepareRecords(batch);
        int submitted = recordsByService.values().stream().mapToInt(JsonArray::size).sum();
        if (submitted == 0) return;

        try {
            var resourceLogs = new JsonArray();
            var scope = new JsonObject().put("name", "com.approok.log");
            for (var group : recordsByService.entrySet()) {
                var scopeLogs = new JsonObject().put("scope", scope).put("logRecords", group.getValue());
                var attributes = new JsonArray().add(attribute("service.name", group.getKey()));
                resourceLogs.add(new JsonObject().put("resource", new JsonObject().put("attributes", attributes))
                        .put("scopeLogs", new JsonArray().add(scopeLogs)));
            }
            String body = new JsonObject().put("resourceLogs", resourceLogs).encode();
            var request = HttpRequest.newBuilder(config.endpoint()).timeout(TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            var response = send(request);
            if (response.statusCode() == 200) {
                long rejected = rejectedCount(response.body(), submitted);
                accepted.add(submitted - rejected);
                dropped.add(rejected);
            } else {
                dropped.add(submitted);
            }
        } catch (InterruptedException interrupted) {
            dropped.add(submitted);
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | RuntimeException failed) {
            dropped.add(submitted);
        }
    }

    private Map<String, JsonArray> prepareRecords(ArrayList<LogExportRecord> batch) {
        var records = new LinkedHashMap<String, JsonArray>();
        for (var record : batch) {
            try {
                if (spi == null || spi.beforeExport(record)) {
                    var encoded = toOtlp(record);
                    records.computeIfAbsent(record.serviceName(), ignored -> new JsonArray()).add(encoded);
                    continue;
                }
            } catch (RuntimeException failed) {
                // Drop just this record and avoid logging exception text from user policy.
            }
            dropped.increment();
        }
        return records;
    }

    private HttpResponse<String> send(HttpRequest request)
            throws InterruptedException, ExecutionException, TimeoutException {
        var response = client.sendAsync(request, RESPONSE);
        try {
            return response.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } finally {
            if (!response.isDone()) response.cancel(true);
        }
    }

    private static long rejectedCount(String body, int submitted) {
        if (body.isBlank()) return 0;
        var partial = new JsonObject(body).getJsonObject("partialSuccess");
        if (partial == null) return 0;
        return Math.clamp(partial.getLong("rejectedLogRecords", 0L), 0L, submitted);
    }

    LoggerApplication.OtlpLogExportStats stats() {
        return new LoggerApplication.OtlpLogExportStats(accepted.sum(), dropped.sum(), pending.size());
    }

    @Override
    public void close() {
        worker.shutdownNow();
        client.shutdownNow();
        var discarded = new ArrayList<LogExportRecord>();
        dropped.add(pending.drainTo(discarded));
    }

    private static JsonObject attribute(String key, String value) {
        return new JsonObject().put("key", key).put("value", new JsonObject().put("stringValue", value));
    }

    private String approvedEventName(String message) {
        return message != null && message.length() <= OtlpLogConfig.MAX_MESSAGE_LENGTH
                ? config.approvedMessages().get(message) : null;
    }

    private JsonObject toOtlp(LogExportRecord copy) {
        Instant time = copy.time();
        LogLevel level = copy.level();
        String message = copy.message();
        String eventName = approvedEventName(message);
        long nanos = time.getEpochSecond() * 1_000_000_000L + time.getNano();
        var attributes = new JsonArray().add(attribute("approok.log.level", level.name()));
        if (eventName != null) attributes.add(attribute("approok.event.name", eventName));
        var record = new JsonObject().put("timeUnixNano", Long.toString(nanos))
                .put("severityText", level.name()).put("severityNumber", severityNumber(level))
                .put("body", new JsonObject().put("stringValue", eventName == null ? "[message omitted]" : message))
                .put("attributes", attributes);
        String traceparent = copy.traceparent();
        if (traceparent != null) {
            record.put("traceId", traceparent.substring(3, 35)).put("spanId", traceparent.substring(36, 52))
                    .put("flags", Integer.parseInt(traceparent.substring(53), 16));
        }
        return record;
    }

    private static int severityNumber(LogLevel level) {
        return switch (level) {
            case TRACE -> 1;
            case DEBUG -> 5;
            case INFO, USER, SYSTEM, AUDIT -> 9;
            case WARNING -> 13;
            case ERROR -> 17;
        };
    }
}
