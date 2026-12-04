package com.approok.core.log;

import com.approok.core.json.JsonObject;
import com.approok.core.log.audit.AuditLog;
import com.approok.core.socket.SocketAddress;
import com.approok.core.type.AuditType;
import com.approok.core.type.LogLevel;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LoggerTest {
    @Test void warnDispatchesTheWarningRecordToTheRegisteredProvider() {
        List<Log> printed = new ArrayList<>();
        ConsoleLogOutputProvider provider = new ConsoleLogOutputProvider() {
            @Override public void printConsole(Log log) { printed.add(log); }
        };
        provider.config(ConsoleLogOutputProvider.defaultConsoleLogOutputProvider(List.of(LogLevel.WARNING)).config());

        Log warning = Logger.create().addLogOutputProvider(provider).warn("low disk space");
        assertEquals(List.of(warning), printed);
        assertEquals(LogLevel.WARNING, warning.getLogLevel());
        assertEquals("low disk space", warning.getMessage());
    }

    @Test void auditRecordRetainsSourceMetadataWithoutChangingTheHash() {
        var record = new AuditLog("invoice-7", new AuditType("Invoice") {
            @Override protected String createMessage() { return "validated"; }
            @Override public JsonObject toJson() { return new JsonObject().put("valid", true); }
        });
        record.setInstant(Instant.ofEpochMilli(1_700_000_000_000L));
        var wire = record.toJson().put("sourceName", "invoice-importer")
                .put("sourceHost", SocketAddress.inetSocketAddress(6020, "127.0.0.1"));

        var decoded = AuditLog.fromJson(new JsonObject(wire.encode()));
        var result = decoded.toJson();
        assertEquals("invoice-importer", decoded.getSourceName());
        assertEquals("127.0.0.1", decoded.getSourceHost());
        assertEquals("invoice-importer", result.getString("sourceName"));
        assertEquals("127.0.0.1", result.getString("sourceHost"));
        assertEquals(wire.getString("hash"), result.getString("hash"));
    }
}
