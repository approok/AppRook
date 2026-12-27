package com.approok.cache;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.eval.ResultEntry;
import com.approok.core.buffer.Buffer;
import com.approok.core.telemetry.AppRookTelemetryBatch;
import com.approok.core.telemetry.AppRookTelemetryJson;
import com.approok.core.telemetry.AppRookTelemetryMessage;
import com.approok.core.telemetry.WiTelemetryMessage;

/** Adapts telemetry values at the wire boundary while retaining typed local cache entries. */
final class TelemetryCacheWire {
    static final String NAME = "system.telemetry.messages";
    // Cache-only single-record batches have no producer batch ID. Older readers use only messages.
    private static final String APP_ROOK_BATCH_ID = "AppRookTelemetryMessage";

    private TelemetryCacheWire() {}

    static boolean isBuiltInRecord(Object value) {
        if (value == null) return false;
        return value.getClass() == WiTelemetryMessage.class || value.getClass() == AppRookTelemetryMessage.class;
    }

    static Object encode(Object value) {
        if (!isBuiltInRecord(value)) return value;
        WiTelemetryMessage record = (WiTelemetryMessage) value;
        var batch = new AppRookTelemetryBatch().setMessages(List.of(record));
        if (record instanceof AppRookTelemetryMessage) batch.setBatchId(APP_ROOK_BATCH_ID);
        Buffer body = AppRookTelemetryJson.encodeBatch(batch);
        try {
            return body.getBytes();
        } finally {
            body.release();
        }
    }

    static Object decode(Object value) {
        if (!(value instanceof byte[] bytes)) return value;
        // Read existing prefixed entries, but always send an ordinary JSON batch.
        boolean prefixed = bytes.length > 0 && bytes[0] == 0;
        Buffer body = Buffer.buffer(prefixed ? Arrays.copyOfRange(bytes, 1, bytes.length) : bytes);
        try {
            var batch = AppRookTelemetryJson.decodeBatch(body);
            var records = batch.getMessages();
            if (records.size() == 1 && records.getFirst() != null) {
                var record = records.getFirst();
                if (!prefixed && !APP_ROOK_BATCH_ID.equals(batch.getBatchId())) return record;
                return new AppRookTelemetryMessage().setId(record.getId()).setType(record.getType())
                        .setSourceNodeId(record.getSourceNodeId()).setSourceNodeName(record.getSourceNodeName())
                        .setTimestamp(record.getTimestamp()).setSeq(record.getSeq()).setPayload(record.getPayload());
            }
        } catch (RuntimeException invalid) {
            // Reply with a standard exception supported by the cluster envelope.
            throw new IllegalArgumentException("Invalid telemetry cache value");
        } finally {
            body.release();
        }
        throw new IllegalArgumentException("Invalid telemetry cache value");
    }

    static EvalResult<Object> mapRows(EvalResult<?> result, Function<Object, Object> convert) {
        List<ResultEntry<Object>> rows = null;
        if (result.getEntries() != null) {
            rows = new ArrayList<>(result.getEntries().size());
            for (var row : result.getEntries()) {
                rows.add(new ResultEntry<>(row.getKey(), convert.apply(row.getValue())));
            }
        }
        return new EvalResult<>(rows, result.getTotalInStore(), result.getScanned(), result.getMatched(),
                result.isOrdered(), result.isPruned(), result.getLimit(), result.getOffset(),
                result.getStartedAtMillis(), result.getDurationNanos());
    }

    static CachePrimaryHandoff.Batch mapPending(CachePrimaryHandoff.Batch batch, UnaryOperator<byte[]> convert) {
        var operations = new ArrayList<CacheDurableStore.Pending>(batch.pending().size());
        for (var operation : batch.pending()) {
            operations.add(new CacheDurableStore.Pending(operation.sequence(), operation.nodeId(), operation.identity(),
                    convert.apply(operation.message()), operation.attempts(), operation.blocked(),
                    operation.stream(), operation.operationSequence(), operation.operationTerm()));
        }
        return new CachePrimaryHandoff.Batch(batch.source(), batch.transferId(), operations,
                batch.dependencies(), batch.covered(), batch.cleanup());
    }
}
