package com.approok.cache;

import com.approok.cache.query.aggregate.*;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.AsyncResult;
import com.approok.core.json.JsonObject;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.CacheMode;
import org.junit.jupiter.api.Test;
import java.util.*;
import static com.approok.cache.query.expr.Q.*;
import static com.approok.cache.query.aggregate.AggregateException.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheAggregateTest {
    private ReplicationFixture fixture() {
        var node = new ReplicationFixture(); node.deterministicWorkers = true; return node;
    }
    private void failure(List<AsyncResult<ScalarAggregateResult>> replies, AggregateException.Code code) {
        assertEquals(1, replies.size()); assertTrue(replies.getFirst().failed());
        assertEquals(code, assertInstanceOf(AggregateException.class, replies.getFirst().cause()).getCode());
    }

    @Test void localCallFreezesItsQueryAndNeverCreatesOutboxEntries() {
        try (var node = fixture()) {
            node.cache.putLocal("a", new JsonObject().put("personId", "P1"));
            node.cache.putLocal("b", new JsonObject().put("personId", "P1"));
            var replies = new ArrayList<AsyncResult<ScalarAggregateResult>>();
            CacheQuery query = CacheQuery.all().countDistinct("personId");
            node.cache.aggregate(query, new AggregateOptions(), replies::add);
            assertTrue(replies.isEmpty());
            query.count().where(key().eq("absent")); node.run();
            assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded(), () -> String.valueOf(replies.getFirst().cause()));
            assertEquals(1, replies.getFirst().result().getValue()); assertTrue(node.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void storeClampsCallerLimitsAndAdmissionRecoversAfterFailure() {
        try (var node = fixture()) {
            node.context.getAppRookConfig().setCacheAggregateMaxConcurrent(1);
            node.context.getAppRookConfig().setCacheAggregateLimits(new AggregateLimits().setMaxScannedEntries(1));
            node.cache.putLocal("a", "a"); node.cache.putLocal("b", "b");
            var first = new ArrayList<AsyncResult<ScalarAggregateResult>>();
            var busy = new ArrayList<AsyncResult<ScalarAggregateResult>>();
            node.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), first::add);
            node.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), busy::add);
            failure(busy, BUSY); node.run(); failure(first, SCAN_LIMIT);
            node.cache.store().remove("b"); first.clear();
            node.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), first::add); node.run();
            assertEquals(1, first.size()); assertTrue(first.getFirst().succeeded());
        }
    }

    @Test void emptyCacheIsZeroButMissingNonStoreOrChangedAuthorityAreFailures() {
        try (var node = fixture()) {
            var replies = new ArrayList<AsyncResult<ScalarAggregateResult>>();
            node.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), replies::add); node.run();
            assertTrue(replies.getFirst().succeeded()); assertEquals(0, replies.getFirst().result().getValue());
            replies.clear(); node.storeNode = false;
            node.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), replies::add); failure(replies, NOT_STORE);
            node.storeNode = true; replies.clear();
            node.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), replies::add);
            node.cache.setPrimaryNodeId("other"); node.run(); failure(replies, STALE_TARGET);
            node.cache.setPrimaryNodeId("primary"); replies.clear();
            node.caching.getCaches().remove(node.cache.getName());
            node.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), replies::add); failure(replies, NOT_STORE);
        }
    }

    @Test void localModeNeverRoutesRemotelyAndWorkerRejectionPreservesCause() {
        try (var node = fixture()) {
            node.cache.config.setCacheMode(CacheMode.LOCAL);
            var replies = new ArrayList<AsyncResult<ScalarAggregateResult>>();
            node.cache.aggregate(CacheQuery.all().count(), new AggregateOptions().setTargetNodeId("other"), replies::add);
            failure(replies, NO_TARGET); replies.clear();
            RuntimeException rejected = new IllegalStateException("worker unavailable"); node.schedulingFailure = rejected;
            node.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), replies::add);
            assertEquals(1, replies.size()); assertSame(rejected, replies.getFirst().cause());
            replies.clear(); node.cache.aggregate(CacheQuery.all().count(), new AggregateOptions(), replies::add); node.run();
            assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded());
        }
    }

    @Test void requestPayloadIsReleasedOnBothSuccessAndDecodeFailure() {
        try (var node = fixture()) {
            for (boolean valid : List.of(true, false)) {
                Buffer encoded = valid ? AggregateProtocol.encodeRequest(new AggregateRequest(1, "data", "primary", true,
                        CacheQuery.all().count(), new AggregateLimits())) : Buffer.buffer("{}");
                // Default WiLabs heap buffers are intentionally unreleasable; exercise a real reference-counted payload.
                Buffer owned;
                try { owned = Buffer.buffer(io.netty.buffer.Unpooled.wrappedBuffer(encoded.getBytes())); }
                finally { encoded.release(); }
                TCPMessage request = new TCPMessage() { @Override public Buffer getPayload() { return owned; } };
                var replies = new ArrayList<AsyncResult<ScalarAggregateResult>>();
                node.caching.getCacheMessageHandler().aggregate(request, replies::add); node.run();
                assertEquals(0, owned.byteBuf().refCnt()); assertEquals(1, replies.size());
                assertEquals(valid, replies.getFirst().succeeded());
            }
        }
    }
}
