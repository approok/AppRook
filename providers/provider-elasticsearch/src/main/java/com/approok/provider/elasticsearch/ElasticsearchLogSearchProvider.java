package com.approok.provider.elasticsearch;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.telemetry.TraceContext;
import com.approok.core.type.LogLevel;
import com.approok.core.utils.HttpResponseBodyLimits;
import com.approok.provider.core.logsearch.LogSearchConnectionOptions;
import com.approok.provider.core.logsearch.LogSearchPage;
import com.approok.provider.core.logsearch.LogSearchProvider;
import com.approok.provider.core.logsearch.LogSearchQuery;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.StreamWriteConstraints;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Log indexing and search against Elasticsearch's JSON API. */
public final class ElasticsearchLogSearchProvider implements LogSearchProvider {
    private static final System.Logger LOGGER = System.getLogger(ElasticsearchLogSearchProvider.class.getName());
    private static final int MAX_EVENT_DEPTH = 64;
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamWriteConstraints(StreamWriteConstraints.builder().maxNestingDepth(MAX_EVENT_DEPTH + 2).build())
            .build());
    private static final Pattern LOG_ID = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final int MAX_PENDING = 32;
    private static final int MAX_REQUEST_BYTES = 64 * 1024;
    private static final int MAX_RESPONSE_BYTES = 8 * 1024 * 1024;
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final byte[] INDEX_DEFINITION = """
            {
              "mappings": {
                "dynamic": "strict",
                "properties": {
                  "logId":      { "type": "keyword" },
                  "timeStamp":  { "type": "long" },
                  "message":    { "type": "text" },
                  "logLevel":   { "type": "keyword" },
                  "trackingId": { "type": "keyword" },
                  "sourceName": { "type": "keyword" },
                  "sourceHost": { "type": "keyword" },
                  "event":      { "type": "object", "enabled": false }
                }
              }
            }
            """.getBytes(StandardCharsets.UTF_8);

    private final HttpClient client;
    private final URI endpoint;
    private final String indexPath;
    private final String authorization;
    private final ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore pending = new Semaphore(MAX_PENDING);
    private final AtomicBoolean closing = new AtomicBoolean();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private volatile Context context;

    private ElasticsearchLogSearchProvider(LogSearchConnectionOptions options, Context context) {
        this.endpoint = options.endpoint();
        this.indexPath = "/" + options.index();
        this.authorization = options.username() == null ? null : "Basic " + Base64.getEncoder().encodeToString(
                (options.username() + ":" + options.password()).getBytes(StandardCharsets.UTF_8));
        this.context = context;
        var transport = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER);
        if (authorization != null && "http".equalsIgnoreCase(endpoint.getScheme())) {
            // This authenticated path is only available for a numeric loopback endpoint.
            transport.proxy(HttpClient.Builder.NO_PROXY);
        }
        this.client = transport.build();
    }

    /**
     * Creates the transport for the supplied settings. The first request checks connectivity and
     * authentication.
     *
     * @param options the connection options for the provider
     * @param context the AppRook runtime context
     * @param handler the callback to invoke for this operation
     */
    public static void open(LogSearchConnectionOptions options, Context context,
                            Handler<AsyncResult<LogSearchProvider>> handler) {
        Objects.requireNonNull(options, "Log search settings are required");
        Objects.requireNonNull(handler, "Log search build handler is required");
        String trace = TraceContext.current();
        Thread.startVirtualThread(() -> {
            AsyncResult<LogSearchProvider> result;
            try {
                result = Future.succeededFuture(new ElasticsearchLogSearchProvider(options, context));
            } catch (RuntimeException | LinkageError error) {
                result = Future.failedFuture(error);
            }
            deliver(context, trace, handler, result);
        });
    }

    @Override
    public void createIndex(Handler<AsyncResult<Void>> handler) {
        submit(() -> {
            var response = request("PUT", indexPath, INDEX_DEFINITION);
            if (!response.path("acknowledged").asBoolean()) throw new IOException("Index creation was not acknowledged");
            return null;
        }, handler);
    }

    @Override
    public void index(String id, JsonObject log, Handler<AsyncResult<Void>> handler) {
        submit(() -> {
            validateId(id);
            request("PUT", indexPath + "/_create/" + id + "?refresh=wait_for", encodeEvent(id, log));
            return null;
        }, handler);
    }

    private static byte[] encodeEvent(String id, JsonObject log) throws IOException {
        Objects.requireNonNull(log, "An AppRook log record is required");
        long time = timestamp(log.getValue("timeStamp"));
        if (!(log.getValue("message") instanceof String message)) {
            throw new IllegalArgumentException("A log requires a text message");
        }
        String level = switch (log.getValue("logLevel")) {
            case LogLevel value -> value.name();
            case String value -> LogLevel.valueOf(value).name();
            case null, default -> throw new IllegalArgumentException("A log requires logLevel");
        };
        return encode(json -> {
            json.writeStartObject();
            json.writeStringField("logId", id);
            json.writeNumberField("timeStamp", time);
            json.writeStringField("message", message);
            json.writeStringField("logLevel", level);
            writeText(json, "trackingId", log.getValue("trackingId"));
            writeText(json, "sourceName", log.getValue("sourceName"));
            writeText(json, "sourceHost", sourceHost(log.getValue("sourceHost")));
            json.writeFieldName("event");
            writeValue(json, log, 0);
            json.writeEndObject();
        });
    }

    private static long timestamp(Object value) {
        if (value instanceof Long || value instanceof Integer || value instanceof Short || value instanceof Byte) {
            return ((Number) value).longValue();
        }
        if (value instanceof BigInteger number) return number.longValueExact();
        throw new IllegalArgumentException("A log requires an integer timeStamp");
    }

    private static Object sourceHost(Object host) {
        return switch (host) {
            case SocketAddress address -> address.host();
            case JsonObject object -> sourceHost(object.toMap());
            case Map<?, ?> map -> map.get("host") != null ? map.get("host") : map.get("hostName");
            case null, default -> host;
        };
    }

    private static void writeText(JsonGenerator json, String field, Object value) throws IOException {
        if (value instanceof String text) json.writeStringField(field, text);
    }

    // Serialize AppRook containers without copying the entire event into an intermediate tree.
    private static void writeValue(JsonGenerator json, Object value, int depth) throws IOException {
        if (depth > MAX_EVENT_DEPTH) throw new IOException("Log JSON exceeds 64 nesting levels");
        switch (value) {
            case JsonObject object -> writeValue(json, object.toMap(), depth);
            case JsonArray array -> writeValue(json, array.getList(Object.class), depth);
            case Map<?, ?> map -> {
                json.writeStartObject();
                for (var field : map.entrySet()) {
                    if (!(field.getKey() instanceof String key)) throw new IOException("A log JSON key must be text");
                    json.writeFieldName(key);
                    writeValue(json, field.getValue(), depth + 1);
                }
                json.writeEndObject();
            }
            case List<?> list -> {
                json.writeStartArray();
                for (Object item : list) writeValue(json, item, depth + 1);
                json.writeEndArray();
            }
            case Instant instant -> json.writeString(instant.toString());
            case SocketAddress address -> {
                json.writeStartObject();
                json.writeStringField("host", address.host());
                json.writeNumberField("port", address.port());
                json.writeEndObject();
            }
            case null -> json.writeNull();
            default -> json.writeObject(value);
        }
    }

    private static byte[] encode(RequestWriter writer) throws IOException {
        var body = new BoundedRequestBody();
        try (var json = JSON.getFactory().createGenerator(body)) {
            json.disable(JsonGenerator.Feature.AUTO_CLOSE_JSON_CONTENT);
            writer.write(json);
        }
        return body.bytes.toByteArray();
    }

    /**
     * Writes one request into the provider's bounded request output.
     */
    @FunctionalInterface
    private interface RequestWriter {
        void write(JsonGenerator json) throws IOException;
    }

    /**
     * Enforces the size limit when encoding a request for Elasticsearch.
     */
    private static final class BoundedRequestBody extends OutputStream {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream(1024);

        @Override
        public void write(int value) throws IOException {
            requireCapacity(1);
            bytes.write(value);
        }

        @Override
        public void write(byte[] values, int start, int length) throws IOException {
            requireCapacity(length);
            bytes.write(values, start, length);
        }

        private void requireCapacity(int length) throws IOException {
            if (length > MAX_REQUEST_BYTES - bytes.size()) {
                throw new IOException("Elasticsearch request exceeds 64 KiB");
            }
        }
    }

    @Override
    public void search(LogSearchQuery query, Handler<AsyncResult<LogSearchPage>> handler) {
        submit(() -> {
            Objects.requireNonNull(query, "Log search query is required");
            var response = request("POST", indexPath + "/_search?allow_partial_search_results=false", encodeQuery(query));
            return decodePage(response, query.size());
        }, handler);
    }

    private static byte[] encodeQuery(LogSearchQuery query) throws IOException {
        var body = JSON.createObjectNode();
        body.put("size", query.size() + 1);
        body.put("track_total_hits", false);
        body.putArray("sort").addObject().put("timeStamp", "desc");
        body.withArray("sort").addObject().put("logId", "asc");
        body.put("_source", "event");

        var bool = body.putObject("query").putObject("bool");
        var filters = bool.putArray("filter");
        if (!query.levels().isEmpty()) {
            var values = filters.addObject().putObject("terms").putArray("logLevel");
            query.levels().forEach(level -> values.add(level.name()));
        }
        if (query.trackingId() != null) filters.addObject().putObject("term").put("trackingId", query.trackingId());
        if (query.source() != null) {
            var source = filters.addObject().putObject("bool");
            source.put("minimum_should_match", 1);
            var should = source.putArray("should");
            should.addObject().putObject("term").put("sourceName", query.source());
            should.addObject().putObject("term").put("sourceHost", query.source());
        }
        if (query.fromMillis() != null || query.toMillis() != null) {
            var range = filters.addObject().putObject("range").putObject("timeStamp");
            if (query.fromMillis() != null) range.put("gte", query.fromMillis());
            if (query.toMillis() != null) range.put("lt", query.toMillis());
        }
        if (query.text() != null && !query.text().isBlank()) {
            bool.putObject("must").putObject("match").putObject("message").put("query", query.text()).put("operator", "and");
        }
        if (query.after() != null) {
            validateId(query.after().id());
            body.putArray("search_after").add(query.after().timeStamp()).add(query.after().id());
        }
        return encode(json -> json.writeTree(body));
    }

    private static LogSearchPage decodePage(JsonNode response, int size) throws IOException {
        if (response.path("timed_out").asBoolean()) throw new IOException("Elasticsearch search timed out");
        JsonNode hits = response.path("hits").path("hits");
        if (!hits.isArray()) throw new IOException("Elasticsearch did not return search hits");
        var records = new ArrayList<LogSearchPage.Hit>(Math.min(size, hits.size()));
        LogSearchQuery.Cursor next = null;
        for (int i = 0; i < Math.min(size, hits.size()); i++) {
            JsonNode hit = hits.get(i);
            JsonNode original = hit.path("_source").path("event");
            JsonNode id = hit.path("_id");
            if (!original.isObject() || !id.isTextual()) throw new IOException("Elasticsearch returned an invalid log hit");
            records.add(new LogSearchPage.Hit(id.asText(), new JsonObject(original.toString())));
            if (i == size - 1 && hits.size() > size) {
                JsonNode sort = hit.path("sort");
                if (!sort.path(0).isIntegralNumber() || !sort.path(1).isTextual()) {
                    throw new IOException("Elasticsearch did not return the log sort key");
                }
                next = new LogSearchQuery.Cursor(sort.get(0).longValue(), sort.get(1).asText());
            }
        }
        return new LogSearchPage(records, next);
    }

    private JsonNode request(String method, String path, byte[] body) throws Exception {
        var builder = HttpRequest.newBuilder(endpoint.resolve(path)).timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json").header("Accept", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        if (authorization != null) builder.header("Authorization", authorization);
        var response = client.sendAsync(builder.build(), HttpResponseBodyLimits.limiting(
                HttpResponse.BodyHandlers.ofByteArray(), MAX_RESPONSE_BYTES));
        HttpResponse<byte[]> reply;
        try {
            reply = response.get(REQUEST_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException | TimeoutException error) {
            response.cancel(true);
            throw error;
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception problem) throw problem;
            throw error;
        }
        if (reply.statusCode() < 200 || reply.statusCode() >= 300) {
            throw new IOException("Elasticsearch returned HTTP " + reply.statusCode());
        }
        if (!reply.headers().firstValue("X-Elastic-Product").filter("Elasticsearch"::equals).isPresent()) {
            throw new IOException("The endpoint did not identify itself as Elasticsearch");
        }
        return JSON.readTree(reply.body());
    }

    private static void validateId(String id) {
        if (id == null || !LOG_ID.matcher(id).matches()) {
            throw new IllegalArgumentException("Use a unique log ID containing letters, digits, '_' or '-'");
        }
    }

    private <T> void submit(Callable<T> operation, Handler<AsyncResult<T>> handler) {
        Objects.requireNonNull(handler, "Log search result handler is required");
        if (closing.get()) {
            handler.handle(Future.failedFuture(new IllegalStateException("Elasticsearch provider is closing")));
            return;
        }
        if (!pending.tryAcquire()) {
            handler.handle(Future.failedFuture(new RejectedExecutionException("Log search operation capacity is full")));
            return;
        }
        Context target = context;
        String trace = TraceContext.current();
        try {
            worker.execute(() -> {
                AsyncResult<T> result;
                try (var ignored = TraceContext.enter(trace)) {
                    result = Future.succeededFuture(operation.call());
                } catch (Exception | LinkageError error) {
                    result = Future.failedFuture(error);
                }
                deliver(target, trace, reply -> {
                    try { handler.handle(reply); }
                    finally { pending.release(); }
                }, result);
            });
        } catch (RejectedExecutionException error) {
            pending.release();
            handler.handle(Future.failedFuture(error));
        }
    }

    @Override
    public void close(Handler<AsyncResult<Void>> handler) {
        Objects.requireNonNull(handler, "Log search close handler is required");
        String trace = TraceContext.current();
        if (closing.compareAndSet(false, true)) {
            closed.orTimeout(30, TimeUnit.SECONDS);
            worker.shutdown();
            Thread.startVirtualThread(() -> {
                try {
                    worker.close();
                    client.close();
                    closed.complete(null);
                } catch (RuntimeException error) {
                    if (!closed.completeExceptionally(error)) {
                        LOGGER.log(System.Logger.Level.WARNING, "Elasticsearch cleanup failed after the close deadline", error);
                    }
                }
            });
        }
        closed.whenComplete((value, error) -> deliver(null, trace, handler,
                error == null ? Future.succeededFuture() : Future.failedFuture(error)));
    }

    private static <T> void deliver(Context context, String trace, Handler<AsyncResult<T>> handler, AsyncResult<T> result) {
        Runnable callback = () -> {
            try (var ignored = TraceContext.enter(trace)) {
                handler.handle(result);
            } catch (RuntimeException error) {
                LOGGER.log(System.Logger.Level.ERROR, "Elasticsearch result callback failed", error);
            }
        };
        if (context != null) {
            try {
                context.runOnContext(ignored -> callback.run());
                return;
            } catch (RejectedExecutionException ignored) {
                // Use an independent callback if the context has shut down.
            }
        }
        Thread.startVirtualThread(callback);
    }

    @Override
    public Context getContext() { return context; }

    @Override
    public void setContext(Context context) { this.context = context; }
}
