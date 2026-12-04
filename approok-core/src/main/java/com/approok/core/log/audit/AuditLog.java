package com.approok.core.log.audit;

import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.type.AuditType;
import com.approok.core.type.LogLevel;
import com.approok.core.utils.Util;

import java.time.Instant;
import java.util.Date;

/**
 * Wraps an application audit event at audit severity. JSON includes the event label,
 * structured data, tracking ID, log time and a hash of the encoded fields.
 */
public class AuditLog extends Log {

    /**
	 * 
	 */
	private static final long serialVersionUID = 2953357316929571650L;
	/** Audit type. */
	AuditType auditType;

    private AuditLog() {
        super(LogLevel.INFO, "");
    }

    /**
     * Creates an audit record whose summary is the event's rendered text.
     * @param trackingId caller's identifier for correlating related records
     * @param auditType audit event to render
     */
    public AuditLog(String trackingId, AuditType auditType) {
        super(LogLevel.AUDIT, auditType.toString());
        this.auditType = auditType;
        setTrackingId(trackingId);
    }

    @Override
    public JsonObject toJson() {
        JsonObject logJson = super.toJson();

        JsonObject json = new JsonObject()
                .put("date", logJson.getString("date"))
                .put("timeStamp", logJson.getString("timeStamp"))
                .put("trackingId", logJson.getString("trackingId"))
                .put("message", getMessage())
                .put("name", auditType.name())
                .put("data", auditType.toJson());

        json.put("hash", Util.generateMD5(json.encode()));
        writeSource(json);
        return json;
    }

    /**
     * Reconstructs an audit record from the fields written by {@link #toJson()} and carries
     * forward the supplied hash. The time stamp is in epoch milliseconds.
     * @param object audit record with its name, message, data and time fields
     * @return reconstructed audit log
     */
    public static Log fromJson(JsonObject object) {
        String trackingId = object.getString("trackingId");
        String name = object.getString("name");

        AuditLog auditLog = new AuditLog(
                trackingId,
                new AuditType(name) {
                    @Override
                    protected String createMessage() {
                        return object.getString("message").substring((name + " - ").length());
                    }

                    @Override
                    public JsonObject toJson() {
                        return object.getJsonObject("data");
                    }
                });

        Instant logTime = Instant.ofEpochMilli(object.getLong("timeStamp"));
        auditLog.setSystem(false);
        auditLog.setDate(Date.from(logTime));
        auditLog.setInstant(logTime);
        auditLog.setTimeStamp(object.getLong("timeStamp"));
        auditLog.setTrackingId(trackingId);

        auditLog.setHash(object.getString("hash"));
        auditLog.readSource(object);
        return auditLog;
    }

    @Override
    public String toDetailString() {
        return toString();
    }
}
