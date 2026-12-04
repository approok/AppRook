package com.approok.cache;

import com.approok.cache.snapshot.*;
import com.approok.cache.query.aggregate.AggregateLimits;
import com.approok.cache.query.eval.ScalarAggregateEvaluator;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.*;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.Test;
import java.math.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static com.approok.cache.snapshot.SnapshotException.Code.*;
import static com.approok.cache.snapshot.SnapshotProtocol.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheSnapshotProtocolTest {
    private final SnapshotTicket ticket = new SnapshotTicket("company", "primary", "boot", "revision", "g1");
    private final SnapshotPolicy policy = new SnapshotPolicy().setEnabled(true);
    private void invalid(Runnable call, SnapshotException.Code code) {
        SnapshotException failure = assertThrows(SnapshotException.class, call::run);
        assertEquals(code, failure.getCode()); assertNull(failure.getCause());
        assertFalse(failure.getMessage().contains("private-value"));
    }
    private byte[] payload(String rows) {
        byte[] head = encodeSmall(new PublishHeader(VERSION, ticket));
        byte[] body = rows.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(4 + head.length + body.length).putInt(head.length).put(head).put(body).array();
    }
    private Decoded read(byte[] bytes) { return decodeRows(bytes, policy, System.nanoTime()); }

    @Test void controlsRejectUnknownMissingDuplicateCoercedAndTrailingFields() {
        String valid = new String(encodeSmall(new Control(VERSION, Operation.BEGIN, "company", "primary", null, "g1")), StandardCharsets.UTF_8);
        for (String raw : List.of("null", "{}", valid + " {}", valid.replace("\"version\":1", "\"version\":\"1\""),
            valid.replace("\"version\":1", "\"version\":1.5"), valid.replace("\"version\":1", "\"version\":1,\"version\":1"),
            valid.replace("\"operation\":\"BEGIN\"", "\"operation\":0"), valid.replace("\"expected\":null,", ""),
            valid.replace("\"generation\":\"g1\"", "\"generation\":\"g1\",\"extra\":\"private-value\""))) {
            Buffer input = Buffer.buffer(raw);
            try { invalid(() -> validate(decodeSmall(input, Control.class)), INVALID_REQUEST); }
            finally { input.release(); }
        }
        Buffer future = Buffer.buffer(valid.replace("\"version\":1", "\"version\":2"));
        try { invalid(() -> validate(decodeSmall(future, Control.class)), UNSUPPORTED_VERSION); }
        finally { future.release(); }
        invalid(() -> validate((Query) null), INVALID_REQUEST);
    }

    @Test void publicationHeadersAndIncompleteArraysFailWithoutReturningAPartialMap() {
        for (byte[] bytes : List.of(new byte[0], ByteBuffer.allocate(8).putInt(Integer.MAX_VALUE).array(),
            ByteBuffer.allocate(9).putInt(4).put("null[".getBytes(StandardCharsets.UTF_8)).array())) {
            Buffer buffer = Buffer.buffer(bytes);
            try { assertThrows(SnapshotException.class, () -> header(buffer)); } finally { buffer.release(); }
        }
        for (String rows : List.of("null", "[", "[{\"key\":\"a\",\"value\":{}}", "[] {}",
            "[{\"key\":\"a\",\"value\":{}},{\"key\":\"a\",\"value\":{}}]",
            "[{\"key\":\"a\",\"value\":{\"id\":1,\"id\":2}}]",
            "[{\"key\":\"a\",\"value\":null}]", "[{\"key\":\"a\",\"value\":{},\"extra\":1}]",
            "[{\"key\":1,\"value\":{}}]", "[{\"key\":\"a\",\"value\":{\"id\":\"private-value\"}},bad]"))
            invalid(() -> read(payload(rows)), INVALID_REQUEST);
    }

    @SuppressWarnings("unchecked")
    @Test void nestedValuesAreImmutableAndNumericIdentityDoesNotLosePrecision() {
        Map<String, Object> value = new LinkedHashMap<>();
        value.put("nested", Collections.singletonMap("nullable", null)); value.put("list", Arrays.asList("one", null));
        byte[] bytes = encodePublish(ticket, List.of(new SnapshotRow("a", value)), policy);
        var frozen = read(bytes).rows();
        assertThrows(UnsupportedOperationException.class, frozen::clear);
        Map<String, Object> row = (Map<String, Object>) frozen.get("a");
        assertThrows(UnsupportedOperationException.class, row::clear);
        assertThrows(UnsupportedOperationException.class, ((Map<?, ?>) row.get("nested"))::clear);
        assertThrows(UnsupportedOperationException.class, ((List<?>) row.get("list"))::clear);
        List<SnapshotRow> numbers = List.of(new SnapshotRow("a", Map.of("id", 1)), new SnapshotRow("b", Map.of("id", new BigDecimal("1.00"))),
            new SnapshotRow("c", Map.of("id", 9007199254740992L)), new SnapshotRow("d", Map.of("id", 9007199254740993L)),
            new SnapshotRow("e", Map.of("id", "1")));
        long count = new ScalarAggregateEvaluator().evaluate(read(encodePublish(ticket, numbers, policy)).rows(),
            CacheQuery.all().countDistinct("id"), new AggregateLimits());
        assertEquals(4, count);
    }

    @Test void encoderRejectsCyclesDuplicateKeysAndUnsupportedValues() {
        Map<String, Object> cyclic = new HashMap<>(); cyclic.put("cycle", cyclic);
        for (Object value : List.of(cyclic, Double.NaN, Double.POSITIVE_INFINITY, new Object(), "x".repeat(4097),
            new BigInteger("1".repeat(129)), Collections.nCopies(1025, 1)))
            invalid(() -> encodePublish(ticket, List.of(new SnapshotRow("a", Map.of("field", value))), policy), INVALID_REQUEST);
        invalid(() -> encodePublish(ticket, List.of(new SnapshotRow("a", Map.of()), new SnapshotRow("a", Map.of())), policy), INVALID_REQUEST);
    }

    @Test void decoderEnforcesItsOwnRowsMemoryDepthAndScalarLimits() {
        byte[] twoRows = payload("[{\"key\":\"a\",\"value\":{}},{\"key\":\"b\",\"value\":{}}]");
        invalid(() -> decodeRows(twoRows, policy.copy().setMaxRows(1), System.nanoTime()), CAPACITY);
        invalid(() -> decodeRows(twoRows, policy.copy().setMaxSnapshotBytes(64), System.nanoTime()), CAPACITY);
        invalid(() -> read(payload("[{\"key\":\"a\",\"value\":{\"deep\":" + "[".repeat(18) + "1" + "]".repeat(18) + "}}]")), INVALID_REQUEST);
        invalid(() -> read(payload("[{\"key\":\"a\",\"value\":{\"text\":\"" + "x".repeat(4097) + "\"}}]")), INVALID_REQUEST);
        invalid(() -> read(payload("[{\"key\":\"a\",\"value\":{\"number\":1e100001}}]")), INVALID_REQUEST);
        String manyFields = java.util.stream.IntStream.range(0, 65).mapToObj(i -> "\"f" + i + "\":0").collect(java.util.stream.Collectors.joining(","));
        invalid(() -> read(payload("[{\"key\":\"a\",\"value\":{" + manyFields + "}}]")), INVALID_REQUEST);
    }

    @Test void deadlineIncludesWorkerWaitAndInterruptionNeverReturnsAnEmptySuccess() {
        byte[] empty = payload("[]");
        invalid(() -> decodeRows(empty, policy, System.nanoTime() - TimeUnit.SECONDS.toNanos(10)), DEADLINE_EXCEEDED);
        Thread.currentThread().interrupt();
        try { invalid(() -> read(empty), DEADLINE_EXCEEDED); }
        finally { Thread.interrupted(); }
    }

    @Test void receiveReleasesOwnedBuffersOnSuccessAndMalformedRequests() {
        try (var node = new ReplicationFixture()) {
            node.deterministicWorkers = true;
            node.context.getAppRookConfig().getCacheSnapshotPolicy().setEnabled(true);
            for (byte[] bytes : List.of("null".getBytes(StandardCharsets.UTF_8),
                encodeSmall(new Control(VERSION, Operation.BEGIN, "company", "primary", null, "g1")))) {
                Buffer owned = Buffer.buffer(io.netty.buffer.Unpooled.wrappedBuffer(bytes));
                TCPMessage message = new TCPMessage() { @Override public Buffer getPayload() { return owned; } };
                message.setNodeId("primary").setCode(TcpMessageCode.TCP_COM_SNAPSHOT_CONTROL);
                var results = new ArrayList<AsyncResult<Buffer>>(); node.caching.snapshots().receive(message, results::add);
                assertEquals(0, owned.byteBuf().refCnt()); assertEquals(1, results.size());
                if (results.getFirst().succeeded()) results.getFirst().result().release();
                else assertEquals(INVALID_REQUEST, assertInstanceOf(SnapshotException.class, results.getFirst().cause()).getCode());
            }
        }
    }
}
