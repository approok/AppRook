package com.approok.cache;

import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.eval.ResultEntry;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.AppRookTelemetryMessage;
import com.approok.core.telemetry.WiTelemetryBatch;
import com.approok.core.telemetry.WiTelemetryJson;
import com.approok.core.telemetry.WiTelemetryMessage;
import com.approok.core.telemetry.WiTelemetryType;
import com.approok.core.type.TcpMessageCode;
import org.apache.commons.lang3.SerializationUtils;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TelemetryCacheWireTest {
    @Test
    void replicatedPutCarriesJsonAndLeavesTheJournalCopyTyped() throws Exception {
        var original = operation();
        var pending = new CacheRemoteQueueEntry("secondary", original);

        var transmitted = filtered(bytes(original), CacheMessage.class);
        assertEquals("node:7", transmitted.getKey());
        assertEquals("primary", transmitted.getPrimaryNodeId());
        assertEquals("stream", transmitted.getReplicationStream());
        assertEquals(4, transmitted.getReplicationSequence());
        assertEquals(2, transmitted.getPrimaryTerm());
        assertEquals(TcpMessageCode.TCP_COM_CACHE_PUT, transmitted.getCode());
        assertRecord(transmitted.valueForPut());
        assertSame(original.getValue(), original.valueForPut());
        assertRecord(pending.getMessage().getValue());
    }

    @Test
    void queryKeepsTypedKeysOrderResultMetadataAndTelemetryValues() throws Exception {
        var rows = List.of(new ResultEntry<>(7L, sample()), new ResultEntry<>(3, sample().setSeq(3)));
        var result = new EvalResult<>(rows, 20, 15, 8, true, true, 2, 1, 100L, 60L);
        var encoded = TelemetryCacheWire.mapRows(result, TelemetryCacheWire::encode);
        var transmitted = filtered(SerializationUtils.serialize(encoded), EvalResult.class);
        var decoded = TelemetryCacheWire.mapRows(transmitted, TelemetryCacheWire::decode);

        assertEquals(List.of(7L, 3), decoded.getEntries().stream().map(ResultEntry::getKey).toList());
        assertEquals(result.toString(), decoded.toString());
        assertRecord(decoded.getEntries().getFirst().getValue());
        assertEquals(3, assertInstanceOf(WiTelemetryMessage.class, decoded.getEntries().getLast().getValue()).getSeq());
    }

    @Test
    void handoffUsesTheWireRepresentationOnlyForTheTransfer() throws Exception {
        var message = operation();
        var data = SerializationUtils.serialize(message.copy());
        var pending = new CacheDurableStore.Pending(9, "secondary", "node-identity", data, 2, false,
                "stream", 4, 2);
        var source = new CachePrimaryHandoff.Source(2, "primary-identity");
        var reply = new CacheMessage<Object>().setCode(TcpMessageCode.TCP_COM_CACHE_HANDOFF_REPLY);
        reply.setCacheName(TelemetryCacheWire.NAME);
        reply.setValue(new CachePrimaryHandoff.Batch(source, "transfer", new ArrayList<>(List.of(pending)),
                Set.of(), Map.of(), Map.of()));

        var transmitted = filtered(bytes(reply), CacheMessage.class);
        var wire = assertInstanceOf(CachePrimaryHandoff.Batch.class, transmitted.getValue()).pending().getFirst();
        assertRecord(filtered(wire.message(), CacheMessage.class).valueForPut());
        var restored = assertInstanceOf(CachePrimaryHandoff.Batch.class, transmitted.handoffResponse()).pending().getFirst();
        assertEquals(pending.sequence(), restored.sequence());
        assertEquals(pending.operationSequence(), restored.operationSequence());
        assertEquals(pending.operationTerm(), restored.operationTerm());
        assertEquals(pending.identity(), restored.identity());
        assertArrayEquals(data, restored.message());
        assertRecord(CacheJournalInput.<CacheMessage<WiTelemetryMessage>>deserialize(restored.message()).getValue());
    }

    @Test
    void ordinaryCacheFramesKeepTheirBinaryDataAndTelemetryRequiresOneTypedRecord() throws Exception {
        var ordinary = new CacheMessage<byte[]>().setCode(TcpMessageCode.TCP_COM_CACHE_PUT);
        ordinary.setCacheName("ordinary");
        ordinary.setValue(new byte[] {1, 3, 5});
        assertArrayEquals(SerializationUtils.serialize(ordinary.copy()), bytes(ordinary));
        assertArrayEquals(ordinary.getValue(), assertInstanceOf(byte[].class, filtered(bytes(ordinary), CacheMessage.class).getValue()));
        var missing = new CacheMessage<String>().setCode(TcpMessageCode.TCP_COM_CACHE_PUT);
        missing.setCacheName(TelemetryCacheWire.NAME);
        missing.setValue("not a telemetry record");
        assertThrows(IllegalArgumentException.class, missing::valueForPut);
        assertThrows(IllegalArgumentException.class, () -> TelemetryCacheWire.decode(new byte[] {'{','}'}));
    }

    @Test
    void aCustomRecordKeepsItsExistingSerialization() {
        var operation = operation();
        var custom = new CustomRecord();
        operation.setValue(custom);
        assertSame(custom, TelemetryCacheWire.encode(custom));
        assertArrayEquals(SerializationUtils.serialize(operation.copy()), bytes(operation));
    }

    private static final class CustomRecord extends WiTelemetryMessage {
        private static final long serialVersionUID = 1L;
    }

    @Test
    void appRookRecordRetainsItsClassOnTheWire() throws Exception {
        var operation = operation();
        operation.setValue(new com.approok.core.telemetry.AppRookTelemetryMessage().setId("app").setSeq(29));
        var restored = filtered(bytes(operation), CacheMessage.class);
        var record = assertInstanceOf(com.approok.core.telemetry.AppRookTelemetryMessage.class, restored.valueForPut());
        assertEquals("app", record.getId());
        assertEquals(29, record.getSeq());
    }

    @Test
    void bothRecordTypesUseTheExistingSingleMessageJsonBatch() {
        for (var record : List.of(sample(), fill(new AppRookTelemetryMessage()))) {
            var bytes = assertInstanceOf(byte[].class, TelemetryCacheWire.encode(record));
            var body = Buffer.buffer(bytes);
            try {
                var messages = WiTelemetryJson.decodeBatch(body).getMessages();
                assertEquals(1, messages.size());
                assertEquals(WiTelemetryMessage.class, messages.getFirst().getClass());
                assertRecord(messages.getFirst());
            } finally {
                body.release();
            }
            var decoded = TelemetryCacheWire.decode(bytes);
            assertEquals(record.getClass(), decoded.getClass());
            assertRecord(decoded);
        }
    }

    @Test
    void existingBatchDecodesAsTheOriginalClassAndRetainsItsBytes() {
        var body = WiTelemetryJson.encodeBatch(new WiTelemetryBatch().setMessages(List.of(sample())));
        try {
            var bytes = body.getBytes();
            var decoded = TelemetryCacheWire.decode(bytes);
            assertEquals(WiTelemetryMessage.class, decoded.getClass());
            assertRecord(decoded);
            assertArrayEquals(bytes, assertInstanceOf(byte[].class, TelemetryCacheWire.encode(decoded)));
        } finally {
            body.release();
        }
    }

    @Test
    void prefixedRecordRemainsReadableAndIsRewrittenAsJson() {
        var bytes = assertInstanceOf(byte[].class, TelemetryCacheWire.encode(sample()));
        var prefixed = new byte[bytes.length + 1];
        System.arraycopy(bytes, 0, prefixed, 1, bytes.length);
        var decoded = TelemetryCacheWire.decode(prefixed);
        assertEquals(AppRookTelemetryMessage.class, decoded.getClass());
        assertRecord(decoded);
        var rewritten = assertInstanceOf(byte[].class, TelemetryCacheWire.encode(decoded));
        assertEquals((byte) '{', rewritten[0]);
        assertEquals(AppRookTelemetryMessage.class, TelemetryCacheWire.decode(rewritten).getClass());
    }

    @Test
    void invalidMessageTypesAndCardinalityAreRejectedForBothClasses() {
        for (var record : List.of(sample(), fill(new AppRookTelemetryMessage()))) {
            var bytes = assertInstanceOf(byte[].class, TelemetryCacheWire.encode(record));
            var invalid = new String(bytes, StandardCharsets.UTF_8).replace("\"HTTP\"", "\"UNKNOWN_TYPE\"");
            assertTrue(invalid.contains("UNKNOWN_TYPE"));
            assertThrows(IllegalArgumentException.class,
                    () -> TelemetryCacheWire.decode(invalid.getBytes(StandardCharsets.UTF_8)));
        }
        for (var rows : List.of("[]", "[null]", "[{},{}]", "[42]")) {
            var invalid = "{\"messages\":" + rows + "}";
            assertThrows(IllegalArgumentException.class,
                    () -> TelemetryCacheWire.decode(invalid.getBytes(StandardCharsets.UTF_8)));
        }
    }

    private static CacheMessage<WiTelemetryMessage> operation() {
        var message = new CacheMessage<WiTelemetryMessage>().setCode(TcpMessageCode.TCP_COM_CACHE_PUT);
        message.setCacheName(TelemetryCacheWire.NAME);
        message.setKey("node:7");
        message.setPrimaryNodeId("primary");
        message.setReplicationStream("stream");
        message.setReplicationSequence(4);
        message.setPrimaryTerm(2);
        message.setValue(sample());
        return message;
    }

    private static WiTelemetryMessage sample() {
        return fill(new WiTelemetryMessage());
    }

    private static WiTelemetryMessage fill(WiTelemetryMessage record) {
        return record.setId("api.request").setType(WiTelemetryType.HTTP).setSourceNodeId("node")
                .setSourceNodeName("örnek").setTimestamp(123L).setSeq(7)
                .setPayload(new JsonObject().put("duration", new BigDecimal("0.1234567890123456789")));
    }

    private static void assertRecord(Object value) {
        var record = assertInstanceOf(WiTelemetryMessage.class, value);
        assertEquals(WiTelemetryType.HTTP, record.getType());
        assertEquals("api.request", record.getId());
        assertEquals("node", record.getSourceNodeId());
        assertEquals("örnek", record.getSourceNodeName());
        assertEquals(123L, record.getTimestamp());
        assertEquals(7, record.getSeq());
        assertEquals(new BigDecimal("0.1234567890123456789"), record.getPayload().toMap().get("duration"));
    }

    private static byte[] bytes(CacheMessage<?> message) {
        Buffer buffer = message.serialize();
        try {
            return buffer.getBytes();
        } finally {
            buffer.release();
        }
    }

    private static <T extends Serializable> T filtered(byte[] bytes, Class<T> type) throws Exception {
        try (var input = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
            input.setObjectInputFilter(ObjectInputFilter.Config.createFilter("!com.approok.core.telemetry.*;*"));
            return type.cast(input.readObject());
        }
    }
}
