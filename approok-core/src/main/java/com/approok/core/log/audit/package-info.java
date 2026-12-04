/**
 * Audit records pair a tracking ID with an {@link com.approok.core.type.AuditType}.
 * The event supplies the name, message and structured data that an
 * {@link com.approok.core.log.audit.AuditLog} renders for a sink.
 * {@snippet :
 * import com.approok.core.json.JsonObject;
 * import com.approok.core.log.audit.AuditLog;
 * import com.approok.core.type.AuditType;
 *
 * AuditType event = new AuditType("order.reviewed") {
 *     @Override protected String createMessage() { return "Order reviewed"; }
 *     @Override public JsonObject toJson() { return new JsonObject().put("orderId", "A42"); }
 * };
 * JsonObject record = new AuditLog("request-7", event).toJson();
 * }
 */
package com.approok.core.log.audit;
