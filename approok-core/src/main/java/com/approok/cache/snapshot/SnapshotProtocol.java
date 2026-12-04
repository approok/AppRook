package com.approok.cache.snapshot;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.approok.cache.query.aggregate.AggregateLimits;
import com.approok.cache.query.eval.ScalarAggregateEvaluator;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.buffer.Buffer;
import java.io.*;
import java.math.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static com.approok.cache.snapshot.SnapshotException.Code.*;

/**
 * Encodes snapshot lifecycle requests and replies and validates publication framing.
 * Check the header before admitting a publication, then decode the row payload under the
 * effective policy. Applications use {@link com.approok.cache.CacheSnapshots} for routing
 * and lifecycle operations.
 */
public final class SnapshotProtocol {
    /** Supported snapshot wire version. */
    public static final int VERSION = 1;
    /** Maximum incoming publication size in bytes. */
    public static final int MAX_WIRE_BYTES = 16 * 1024 * 1024;
    /** Maximum encoded size in bytes for control and query payloads. */
    public static final int MAX_SMALL_BYTES = 65_536;
    /** Identifies the control operation requested for a snapshot generation. */
    public enum Operation { /** Begins a snapshot transfer. */ BEGIN, /** Cancels a pending snapshot start. */ CANCEL_BEGIN, /** Invalidates the affected snapshot transfer. */ INVALIDATE }
    /**
     * Carries a fenced lifecycle operation to one target.
     * @param version wire version
     * @param operation requested lifecycle action
     * @param scopeKey scope on which to act
     * @param targetNodeId explicit receiver
     * @param expected ticket used to fence the operation, possibly null for a new begin
     * @param generation caller's load identifier for begin or cancel, null for invalidate
     */
    public record Control(int version, Operation operation, String scopeKey, String targetNodeId,
                          SnapshotTicket expected, String generation) { }
    /**
     * Acknowledges a lifecycle operation.
     * @param version wire version
     * @param ticket returned ticket, or null for an acknowledged cancellation
     */
    public record ControlReply(int version, SnapshotTicket ticket) { }
    /**
     * Identifies the load before the target admits the row decode.
     * @param version wire version
     * @param ticket load for which the rows are being sent
     */
    public record PublishHeader(int version, SnapshotTicket ticket) { }
    /**
     * Acknowledges a successful publication.
     * @param version wire version
     * @param snapshot ready handle for the installed view
     */
    public record PublishReply(int version, ReadySnapshot snapshot) { }
    /**
     * Requests a bounded scalar count on an acknowledged view.
     * @param version wire version
     * @param snapshot ready view to scan
     * @param query scalar count descriptor
     * @param limits requested count budget
     */
    public record Query(int version, ReadySnapshot snapshot, CacheQuery query, AggregateLimits limits) { }
    /**
     * Carries an independently decoded dataset and its estimated size.
     * @param rows decoded cache rows keyed by row ID
     * @param accountedBytes estimated decoded size in bytes
     */
    public record Decoded(Map<Object, ?> rows, long accountedBytes) { }

    private static final ObjectMapper JSON = new ObjectMapper()
        .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    static {
        JSON.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
            .maxNestingDepth(64).maxStringLength(4096).maxNumberLength(128).build());
    }
    private SnapshotProtocol() { }
    /**
     * Checks that the supplied version matches this implementation's protocol version.
     *
     * @param v protocol version to validate
     * @throws SnapshotException if the version is unsupported
     */
    public static void version(int v) { if (v != VERSION) throw new SnapshotException(UNSUPPORTED_VERSION); }
    /**
     * Validates a snapshot protocol identifier.
     *
     * @param v nonblank identifier of at most 256 characters
     * @throws SnapshotException if the identifier is null, blank, or too long
     */
    public static void name(String v) { if (v == null || v.isBlank() || v.length() > 256) throw new SnapshotException(INVALID_REQUEST); }
    /**
     * Validates the identifiers in a snapshot ticket.
     *
     * @param t ticket carrying scope, target, incarnation, revision and generation identifiers
     * @throws SnapshotException if the ticket or one of its identifiers is invalid
     */
    public static void ticket(SnapshotTicket t) {
        if (t == null) throw new SnapshotException(INVALID_REQUEST);
        name(t.scopeKey()); name(t.targetNodeId()); name(t.incarnation()); name(t.revision()); name(t.generation());
    }
    /**
     * Validates a published snapshot's ticket and publication identifier.
     *
     * @param r metadata describing the ready snapshot
     * @throws SnapshotException if the publication is invalid
     */
    public static void ready(ReadySnapshot r) {
        if (r == null) throw new SnapshotException(INVALID_REQUEST);
        ticket(r.ticket()); name(r.publicationId());
    }
    /**
     * Validates a control request and checks that its snapshot ticket, when present, matches the request scope and target.
     *
     * @param r control request to check
     * @throws SnapshotException if the request or its version, target, or operation fields are invalid
     */
    public static void validate(Control r) {
        if (r == null) throw new SnapshotException(INVALID_REQUEST);
        version(r.version()); name(r.scopeKey()); name(r.targetNodeId());
        if (r.expected() != null) {
            ticket(r.expected());
            if (!r.scopeKey().equals(r.expected().scopeKey()) || !r.targetNodeId().equals(r.expected().targetNodeId()))
                throw new SnapshotException(INVALID_REQUEST);
        }
        if (r.operation() == Operation.BEGIN || r.operation() == Operation.CANCEL_BEGIN) name(r.generation());
        else if (r.operation() != Operation.INVALIDATE || r.expected() == null || r.generation() != null)
            throw new SnapshotException(INVALID_REQUEST);
    }
    /**
     * Validates the query's protocol version, snapshot metadata, limits and aggregate expression.
     *
     * @param r query request to check
     * @throws SnapshotException if the request or its snapshot fields are invalid
     */
    public static void validate(Query r) {
        if (r == null) throw new SnapshotException(INVALID_REQUEST);
        version(r.version()); ready(r.snapshot());
        if (r.limits() == null) throw new SnapshotException(INVALID_REQUEST);
        r.limits().boundedBy(r.limits()); ScalarAggregateEvaluator.validate(r.query());
    }

    /**
     * Encodes a control or query payload as JSON under the small message limit.
     * @param value payload to encode
     * @return independent JSON bytes
     * @throws SnapshotException if encoding or the size check fails
     */
    public static byte[] encodeSmall(Object value) { return encode(value, MAX_SMALL_BYTES); }
    private static byte[] encode(Object value, int limit) {
        try {
            LimitedOutput out = new LimitedOutput(limit);
            JSON.writeValue(out, value); return out.toByteArray();
        } catch (Exception failure) { throw sanitized(failure); }
    }
    /**
     * Decodes a JSON payload under the small message limit. The caller retains its buffer.
     * @param payload input buffer
     * @param type payload class
     * @param <T> expected type
     * @return decoded payload
     * @throws SnapshotException if buffer length or JSON is invalid
     */
    public static <T> T decodeSmall(Buffer payload, Class<T> type) {
        if (payload == null || payload.length() < 1 || payload.length() > MAX_SMALL_BYTES) throw new SnapshotException(INVALID_REQUEST);
        return decode(payload.getBytes(), type);
    }
    private static <T> T decode(byte[] bytes, Class<T> type) {
        try { return JSON.readValue(bytes, type); }
        catch (Exception failure) { throw sanitized(failure); }
    }
    private static SnapshotException sanitized(Exception e) {
        return e instanceof SnapshotException s ? s : new SnapshotException(INVALID_REQUEST);
    }

    /**
     * Encodes a four-byte header length, JSON header and complete JSON row array. The
     * configured policy limits both serialized bytes and row structure.
     * @param ticket current load fence
     * @param rows complete rows with unique keys
     * @param policy caller-side publication limits
     * @return independently encoded bytes
     * @throws SnapshotException if the rows or publication exceed validation limits
     */
    public static byte[] encodePublish(SnapshotTicket ticket, List<SnapshotRow> rows, SnapshotPolicy policy) {
        ticket(ticket);
        if (rows == null || rows.size() > policy.getMaxRows()) throw new SnapshotException(CAPACITY);
        try {
            byte[] header = encode(new PublishHeader(VERSION, ticket), 4096);
            LimitedOutput output = new LimitedOutput(policy.getMaxSerializedBytes());
            DataOutputStream prefix = new DataOutputStream(output); prefix.writeInt(header.length); prefix.write(header);
            Budget budget = new Budget(policy, System.nanoTime());
            Set<String> keys = new HashSet<>();
            try (JsonGenerator json = JSON.getFactory().createGenerator(output)) {
                json.writeStartArray();
                for (SnapshotRow row : rows) {
                    budget.check();
                    if (row == null || row.value() == null) throw new SnapshotException(INVALID_REQUEST);
                    name(row.key());
                    if (!keys.add(row.key())) throw new SnapshotException(INVALID_REQUEST);
                    budget.add(96 + stringBytes(row.key()));
                    json.writeStartObject(); json.writeStringField("key", row.key()); json.writeFieldName("value");
                    writeValue(json, row.value(), budget, 0); json.writeEndObject();
                }
                json.writeEndArray();
            }
            return output.toByteArray();
        } catch (Exception failure) { throw sanitized(failure); }
    }
    /**
     * Validates the envelope bounds and reads the header without decoding the rows or
     * releasing the supplied buffer.
     * @param payload framed publication bytes
     * @return validated header
     * @throws SnapshotException if framing, limits, version or ticket validation fails
     */
    public static PublishHeader header(Buffer payload) {
        if (payload == null || payload.length() < 6 || payload.length() > MAX_WIRE_BYTES) throw new SnapshotException(CAPACITY);
        int size = payload.getInt(0);
        if (size < 1 || size > 4096 || size > payload.length() - 5) throw new SnapshotException(INVALID_REQUEST);
        PublishHeader header = decode(payload.getBytes(4, size + 4), PublishHeader.class);
        if (header == null) throw new SnapshotException(INVALID_REQUEST);
        version(header.version()); ticket(header.ticket()); return header;
    }
    /**
     * Decodes the row section of a publication whose header has already been validated.
     * @param payload complete framed publication bytes
     * @param policy receiving store limits
     * @param started monotonic start reading in nanoseconds, including worker wait
     * @return decoded rows and accounted byte size
     * @throws SnapshotException if decoding, validation or resource checks fail
     */
    public static Decoded decodeRows(byte[] payload, SnapshotPolicy policy, long started) {
        Budget budget = new Budget(policy, started);
        Map<Object, Object> rows = new LinkedHashMap<>();
        try {
            int offset = java.nio.ByteBuffer.wrap(payload).getInt() + 4;
            try (JsonParser json = JSON.getFactory().createParser(payload, offset, payload.length - offset)) {
                expect(json.nextToken(), JsonToken.START_ARRAY);
                while (json.nextToken() != JsonToken.END_ARRAY) {
                    budget.check();
                    if (rows.size() >= policy.getMaxRows()) throw new SnapshotException(CAPACITY);
                    expect(json.currentToken(), JsonToken.START_OBJECT);
                    expect(json.nextToken(), JsonToken.FIELD_NAME);
                    if (!"key".equals(json.currentName())) throw new SnapshotException(INVALID_REQUEST);
                    expect(json.nextToken(), JsonToken.VALUE_STRING); String key = json.getText(); name(key);
                    expect(json.nextToken(), JsonToken.FIELD_NAME);
                    if (!"value".equals(json.currentName())) throw new SnapshotException(INVALID_REQUEST);
                    expect(json.nextToken(), JsonToken.START_OBJECT);
                    budget.add(96 + stringBytes(key));
                    Object value = readValue(json, budget, 0);
                    expect(json.nextToken(), JsonToken.END_OBJECT);
                    if (rows.putIfAbsent(key, value) != null) throw new SnapshotException(INVALID_REQUEST);
                }
                if (json.nextToken() != null) throw new SnapshotException(INVALID_REQUEST);
            }
            budget.check();
            return new Decoded(Collections.unmodifiableMap(rows), budget.bytes);
        } catch (Exception failure) { throw sanitized(failure); }
    }
    private static void expect(JsonToken actual, JsonToken expected) {
        if (actual != expected) throw new SnapshotException(INVALID_REQUEST);
    }
    private static long stringBytes(String text) { return 40L + 2L * text.length(); }
    private static void string(String text) {
        if (text == null || text.length() > 4096) throw new SnapshotException(INVALID_REQUEST);
    }
    private static void writeValue(JsonGenerator json, Object value, Budget budget, int depth) throws IOException {
        budget.depth(depth);
        if (value == null) { budget.add(16); json.writeNull(); }
        else if (value instanceof String s) { string(s); budget.add(stringBytes(s)); json.writeString(s); }
        else if (value instanceof Boolean b) { budget.add(16); json.writeBoolean(b); }
        else if (value instanceof Number n) {
            String text = n.toString();
            if (!(n instanceof Byte || n instanceof Short || n instanceof Integer || n instanceof Long || n instanceof BigInteger
                || n instanceof BigDecimal || n instanceof Float || n instanceof Double) || text.length() > 128)
                throw new SnapshotException(INVALID_REQUEST);
            BigDecimal decimal;
            try { decimal = new BigDecimal(text); } catch (NumberFormatException invalid) { throw new SnapshotException(INVALID_REQUEST); }
            if (Math.abs((long) decimal.scale()) > 100_000) throw new SnapshotException(INVALID_REQUEST);
            budget.add(160); json.writeNumber(text);
        } else if (value instanceof Map<?, ?> map) {
            if (map.size() > 64) throw new SnapshotException(INVALID_REQUEST);
            budget.add(64); json.writeStartObject();
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) throw new SnapshotException(INVALID_REQUEST);
                string(key); budget.add(48 + stringBytes(key)); json.writeFieldName(key);
                writeValue(json, entry.getValue(), budget, depth + 1);
            }
            json.writeEndObject();
        } else if (value instanceof List<?> list) {
            if (list.size() > 1024) throw new SnapshotException(INVALID_REQUEST);
            budget.add(32 + 8L * list.size()); json.writeStartArray();
            for (Object item : list) writeValue(json, item, budget, depth + 1);
            json.writeEndArray();
        } else throw new SnapshotException(INVALID_REQUEST);
    }
    private static Object readValue(JsonParser json, Budget budget, int depth) throws IOException {
        budget.depth(depth);
        if (json.currentToken() == JsonToken.START_OBJECT) {
            budget.add(64); Map<String, Object> map = new LinkedHashMap<>();
            while (json.nextToken() != JsonToken.END_OBJECT) {
                expect(json.currentToken(), JsonToken.FIELD_NAME);
                if (map.size() >= 64) throw new SnapshotException(INVALID_REQUEST);
                String key = json.currentName(); string(key); budget.add(48 + stringBytes(key));
                json.nextToken(); map.put(key, readValue(json, budget, depth + 1));
            }
            return Collections.unmodifiableMap(map);
        }
        if (json.currentToken() == JsonToken.START_ARRAY) {
            budget.add(32); List<Object> list = new ArrayList<>();
            while (json.nextToken() != JsonToken.END_ARRAY) {
                if (list.size() >= 1024) throw new SnapshotException(INVALID_REQUEST);
                budget.add(8); list.add(readValue(json, budget, depth + 1));
            }
            return Collections.unmodifiableList(list);
        }
        if (json.currentToken() == JsonToken.VALUE_STRING) {
            String text = json.getText(); string(text); budget.add(stringBytes(text)); return text;
        }
        if (json.currentToken() == JsonToken.VALUE_NULL) { budget.add(16); return null; }
        if (json.currentToken() == JsonToken.VALUE_TRUE || json.currentToken() == JsonToken.VALUE_FALSE) {
            budget.add(16); return json.getBooleanValue();
        }
        if (json.currentToken() == JsonToken.VALUE_NUMBER_INT || json.currentToken() == JsonToken.VALUE_NUMBER_FLOAT) {
            budget.add(160); BigDecimal number = json.getDecimalValue();
            if (Math.abs((long) number.scale()) > 100_000) throw new SnapshotException(INVALID_REQUEST);
            return number;
        }
        throw new SnapshotException(INVALID_REQUEST);
    }
    /** Tracks the decoder's time and memory budget as rows are accepted. */
    private static final class Budget {
        final SnapshotPolicy policy; final long started; long bytes = 64;
        Budget(SnapshotPolicy policy, long started) { this.policy = policy; this.started = started; add(0); }
        void add(long amount) {
            check();
            if (amount > policy.getMaxSnapshotBytes() - bytes) throw new SnapshotException(CAPACITY);
            bytes += amount;
        }
        void depth(int depth) { if (depth > 16) throw new SnapshotException(INVALID_REQUEST); check(); }
        void check() {
            if (Thread.currentThread().isInterrupted() || System.nanoTime() - started >= TimeUnit.MILLISECONDS.toNanos(policy.getMaxPublishMillis()))
                throw new SnapshotException(DEADLINE_EXCEEDED);
        }
    }
    /** Stops encoding when the byte limit for an output would be exceeded. */
    private static final class LimitedOutput extends ByteArrayOutputStream {
        final int limit;
        LimitedOutput(int limit) { super(Math.min(4096, limit)); this.limit = limit; }
        private void reserve(int size) { if (size > limit - count) throw new SnapshotException(CAPACITY); }
        @Override public synchronized void write(int value) { reserve(1); super.write(value); }
        @Override public synchronized void write(byte[] value, int off, int len) { reserve(len); super.write(value, off, len); }
    }
}
