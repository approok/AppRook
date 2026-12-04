package com.approok.cache.query.aggregate;

import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.approok.cache.query.eval.ScalarAggregateEvaluator;
import com.approok.core.buffer.Buffer;
import static com.approok.cache.query.aggregate.AggregateException.Code.*;

/**
 * Validates scalar count payloads at the transport boundary. Request validation checks
 * version, routing fields and supported query shape. Result validation checks version,
 * operation, count and store ID. Decode reads the caller's buffer without releasing it.
 */
public final class AggregateProtocol {
    /** Version emitted by the scalar count transport. */
    public static final int VERSION = 1;
    /** Maximum encoded request length in bytes. */
    public static final int MAX_REQUEST_BYTES = 65_536;
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
    static {
        MAPPER.getFactory().setStreamReadConstraints(StreamReadConstraints.builder()
                .maxNestingDepth(64).maxStringLength(MAX_REQUEST_BYTES).maxNumberLength(1000).build());
    }
    private AggregateProtocol() { }

    /**
     * Validates and encodes a request as JSON.
     * @param request versioned count request
     * @return a new caller-owned buffer
     * @throws AggregateException for an invalid, unsupported or oversized request
     */
    public static Buffer encodeRequest(AggregateRequest request) {
        validate(request);
        try {
            byte[] bytes = MAPPER.writeValueAsBytes(request);
            if (bytes.length > MAX_REQUEST_BYTES) throw new AggregateException(INVALID_REQUEST);
            return Buffer.buffer(bytes);
        } catch (AggregateException failure) { throw failure; }
        catch (Exception failure) { throw new AggregateException(INVALID_REQUEST); }
    }
    /**
     * Decodes and validates JSON from the supplied buffer.
     * @param payload encoded request
     * @return decoded request
     * @throws AggregateException for an invalid, unsupported or oversized request
     */
    public static AggregateRequest decodeRequest(Buffer payload) {
        if (payload == null || payload.length() == 0 || payload.length() > MAX_REQUEST_BYTES)
            throw new AggregateException(INVALID_REQUEST);
        try {
            AggregateRequest request = MAPPER.readValue(payload.getBytes(), AggregateRequest.class);
            validate(request); return request;
        } catch (AggregateException failure) { throw failure; }
        catch (Exception failure) { throw new AggregateException(INVALID_REQUEST); }
    }
    /**
     * Encodes a validated scalar reply.
     * @param result count reply
     * @return a new caller-owned buffer
     * @throws AggregateException if validation or encoding fails
     */
    public static Buffer encodeResult(ScalarAggregateResult result) {
        validate(result);
        try { return Buffer.buffer(MAPPER.writeValueAsBytes(result)); }
        catch (Exception failure) { throw new AggregateException(INVALID_RESPONSE); }
    }
    /**
     * Decodes a scalar reply of at most 2048 bytes.
     * @param payload encoded reply
     * @return validated reply
     * @throws AggregateException if validation or decoding fails
     */
    public static ScalarAggregateResult decodeResult(Buffer payload) {
        if (payload == null || payload.length() == 0 || payload.length() > 2048)
            throw new AggregateException(INVALID_RESPONSE);
        try {
            ScalarAggregateResult result = MAPPER.readValue(payload.getBytes(), ScalarAggregateResult.class);
            validate(result); return result;
        } catch (AggregateException failure) { throw failure; }
        catch (Exception failure) { throw new AggregateException(INVALID_RESPONSE); }
    }
    private static void validate(AggregateRequest request) {
        if (request == null) throw new AggregateException(INVALID_REQUEST);
        if (request.protocolVersion() != VERSION) throw new AggregateException(UNSUPPORTED_VERSION);
        if (!validName(request.cacheName()) || !validName(request.targetNodeId()) || request.limits() == null)
            throw new AggregateException(INVALID_REQUEST);
        request.limits().boundedBy(request.limits());
        ScalarAggregateEvaluator.validate(request.query());
    }
    private static void validate(ScalarAggregateResult result) {
        if (result == null || result.protocolVersion() != VERSION || result.op() == null || !result.op().isScalar()
                || result.value() < 0 || !validName(result.evaluatedNodeId())) throw new AggregateException(INVALID_RESPONSE);
    }
    private static boolean validName(String value) { return value != null && !value.isBlank() && value.length() <= 256; }
}
