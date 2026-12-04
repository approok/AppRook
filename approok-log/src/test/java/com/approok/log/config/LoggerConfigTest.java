package com.approok.log.config;

import com.approok.core.json.JsonObject;
import com.approok.core.log.EventBusLogOutputConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoggerConfigTest {
    @Test
    void jsonOverridesBatchSizeAndKeepsTheSharedDefaultAnnounceAddress() {
        LoggerConfig config = LoggerConfig.of(new JsonObject().put("pushBatchSize", 31));

        assertEquals(31, config.getPushBatchSize());
        assertEquals(LoggerConfig.DEFAULT_LOGGER_CACHED_LOG_COUNT, config.getCachedLogCount());
        assertEquals(EventBusLogOutputConfig.DEFAULT_LOG_ANNOUNCE_ADDRESS, config.getAnnounceAddress());
    }

    @Test
    void mongoMajorityAcknowledgementIsOptIn() {
        assertFalse(LoggerConfig.of(new JsonObject()).isMongoMajorityWrites());
        assertTrue(LoggerConfig.of(new JsonObject().put("mongoMajorityWrites", true)).isMongoMajorityWrites());
    }
}
