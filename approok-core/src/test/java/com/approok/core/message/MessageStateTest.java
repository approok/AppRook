package com.approok.core.message;

import com.approok.core.buffer.Buffer;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.Json;
import com.approok.core.type.AsyncMessageStatus;
import org.apache.commons.lang3.SerializationUtils;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Field;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class MessageStateTest {
    private static void state(AbstractInteractMessage message, AsyncMessageStatus status) {
        assertEquals(status, message.getStatus());
        assertEquals(status == AsyncMessageStatus.SUCCEEDED, message.succeeded());
        assertEquals(status == AsyncMessageStatus.FAILED, message.failed());
        assertEquals(message.failed(), message.isFailed());
        assertEquals(message.failed(), message.cause() != null);
    }

    @Test void requestsStartPendingAndCauseAloneAlwaysMarksFailure() {
        for (AbstractInteractMessage message : List.of(new TCPMessage(), new EventBusMessage("request"))) {
            state(message, AsyncMessageStatus.CREATED);
            Throwable error = new IllegalStateException("failure");
            message.setCause(error);
            state(message, AsyncMessageStatus.FAILED);
            assertSame(error, message.cause());
            message.setCause(null);
            state(message, AsyncMessageStatus.FAILED);
            assertSame(error, message.cause());
            message.setStatus(AsyncMessageStatus.SUCCEEDED);
            state(message, AsyncMessageStatus.SUCCEEDED);
            message.setCause(error);
            state(message, AsyncMessageStatus.FAILED);
            message.setStatus(AsyncMessageStatus.CREATED);
            state(message, AsyncMessageStatus.CREATED);
            message.setStatus(AsyncMessageStatus.FAILED);
            state(message, AsyncMessageStatus.FAILED);
            assertThrows(NullPointerException.class, () -> message.setStatus(null));
        }
    }

    @Test void failureConstructorsNormalizeMissingCauses() {
        state(new TCPMessage((Throwable) null), AsyncMessageStatus.FAILED);
        state(new EventBusMessage((Throwable) null), AsyncMessageStatus.FAILED);
        Throwable error = new Exception("timeout");
        assertSame(error, new TCPMessage(error).cause());
        assertSame(error, new EventBusMessage(error).cause());
    }

    @Test void copyingAndJavaWireRoundTripsPreserveAllThreeStates() {
        for (AbstractInteractMessage message : List.of(new TCPMessage(), new EventBusMessage("request"))) {
            for (AsyncMessageStatus status : AsyncMessageStatus.values()) {
                message.setStatus(status);
                if (status == AsyncMessageStatus.FAILED) message.setCause(new Exception("wire failure"));
                state((AbstractInteractMessage) message.copy(), status);
                AbstractInteractMessage decoded = AbstractMessage.deserialize(message.serialize());
                state(decoded, status);
                assertEquals(message.getId(), decoded.getId());
                if (status == AsyncMessageStatus.FAILED) {
                    assertEquals("wire failure", decoded.cause().getMessage());
                }
            }
        }
    }

    @Test void tcpToEventBusConversionPreservesPendingSuccessAndFailure() {
        TCPMessage tcp = new TCPMessage();
        for (AsyncMessageStatus status : AsyncMessageStatus.values()) {
            tcp.setStatus(status);
            EventBusMessage converted = new EventBusMessage(tcp);
            state(converted, status);
            assertSame(tcp.cause(), converted.cause());
        }
    }

    @Test void legacyInconsistentWireDataIsNormalizedDuringCopyAndDeserialization() throws Exception {
        // Emulate an old node that sent CREATED/SUCCEEDED together with a cause.
        Field cause = AbstractInteractMessage.class.getDeclaredField("cause");
        cause.setAccessible(true);
        Field status = AbstractInteractMessage.class.getDeclaredField("status");
        status.setAccessible(true);
        for (AsyncMessageStatus oldStatus : AsyncMessageStatus.values()) {
            TCPMessage legacy = new TCPMessage();
            status.set(legacy, oldStatus);
            cause.set(legacy, new Exception("legacy failure"));
            state(legacy.copy(), AsyncMessageStatus.FAILED);
            state(SerializationUtils.deserialize(SerializationUtils.serialize(legacy)), AsyncMessageStatus.FAILED);
        }
        TCPMessage missingCause = new TCPMessage();
        status.set(missingCause, AsyncMessageStatus.FAILED);
        state(SerializationUtils.deserialize(SerializationUtils.serialize(missingCause)), AsyncMessageStatus.FAILED);
    }

    @Test void jsonStatusAndCauseUseTheSameStateAndExposeTheActualError() {
        TCPMessage decoded = TCPMessage.fromBuffer(Buffer.buffer(
                "{\"status\":\"FAILED\",\"cause\":{\"message\":\"json failure\"}}"));
        state(decoded, AsyncMessageStatus.FAILED);
        assertEquals("json failure", decoded.cause().getMessage());
        String json = Json.encode(decoded);
        assertTrue(json.contains("json failure"));
        assertFalse(json.contains("\"failed\""));
        state(TCPMessage.fromBuffer(Buffer.buffer("{\"status\":\"FAILED\"}")), AsyncMessageStatus.FAILED);
        state(TCPMessage.fromBuffer(Buffer.buffer("{\"status\":\"SUCCEEDED\"}")), AsyncMessageStatus.SUCCEEDED);
        state(TCPMessage.fromBuffer(Buffer.buffer("{}")), AsyncMessageStatus.CREATED);
    }
}
