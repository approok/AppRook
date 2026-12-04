package com.approok.cache;

import com.approok.cache.query.aggregate.*;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.model.AggregationOp;
import com.approok.core.buffer.Buffer;
import org.junit.jupiter.api.Test;
import static com.approok.cache.query.aggregate.AggregateException.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class AggregateProtocolTest {
    @Test void wireVersionShapeLimitsAndResponseTypeAreValidated() {
        var request = new AggregateRequest(1, "data", "primary", true, CacheQuery.all().count(), new AggregateLimits());
        Buffer encoded = AggregateProtocol.encodeRequest(request);
        try {
            assertEquals(AggregationOp.COUNT, AggregateProtocol.decodeRequest(encoded).query().getAggregation().getOp());
            String json = encoded.toString();
            for (String invalid : new String[]{json.replace("\"protocolVersion\":1", "\"protocolVersion\":2"),
                    json.replace("\"maxScannedEntries\":50000", "\"maxScannedEntries\":0"),
                    json.replace("\"maxScannedEntries\":50000", "\"maxScannedEntries\":1.5"),
                    json.replace("\"protocolVersion\":1", "\"protocolVersion\":\"1\""),
                    json.replace("\"op\":\"COUNT\"", "\"op\":2"),
                    json.replace("\"protocolVersion\":1", "\"protocolVersion\":1,\"protocolVersion\":1"),
                    json.substring(0, json.length() - 1) + ",\"extra\":true}", json + " {}"}) {
                Buffer payload = Buffer.buffer(invalid);
                try { assertThrows(AggregateException.class, () -> AggregateProtocol.decodeRequest(payload)); }
                finally { payload.release(); }
            }
        } finally { encoded.release(); }
        Buffer oversized = Buffer.buffer(" ".repeat(AggregateProtocol.MAX_REQUEST_BYTES + 1));
        try { assertThrows(AggregateException.class, () -> AggregateProtocol.decodeRequest(oversized)); }
        finally { oversized.release(); }
        for (String invalid : new String[]{"{}", "{\"entries\":[]}",
                "{\"protocolVersion\":1,\"op\":\"COUNT\",\"value\":-1,\"evaluatedNodeId\":\"primary\"}",
                "{\"protocolVersion\":1,\"op\":\"COUNT\",\"value\":1.5,\"evaluatedNodeId\":\"primary\"}"}) {
            Buffer payload = Buffer.buffer(invalid);
            try { assertEquals(INVALID_RESPONSE, assertThrows(AggregateException.class, () -> AggregateProtocol.decodeResult(payload)).getCode()); }
            finally { payload.release(); }
        }
    }
}
