package com.approok.log.store;

import java.util.List;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;

/** Optional log store contract for confirming individual records and replaying ambiguous writes. */
public interface AcknowledgingLogStoreProvider extends LogStoreProvider {
    /**
     * Writes the records asynchronously. The handler receives one outcome per record in input order.
     * A failed result leaves the whole batch unconfirmed. Replays use the original identities and
     * must neither create duplicate records nor replace previously stored data.
     *
     * @param records records to store. Do not modify their contents
     * @param handler completion handler, invoked once
     */
    void writeBatch(List<Write> records, Handler<AsyncResult<List<Outcome>>> handler);

    /** A store identity assigned at ingestion and the existing log document. */
    record Write(String id, JsonObject document) {}

    /** The result of attempting one record. */
    enum Outcome {
        /** The record was acknowledged, or the same identity was already stored. */
        STORED,
        /** The attempt failed temporarily or the result was ambiguous. */
        RETRY,
        /** The store rejected the record permanently. */
        REJECTED
    }
}
