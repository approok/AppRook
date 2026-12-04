/**
 * Shared identifiers used when configuring cluster membership, caches and transport.
 * Choose the constant for the domain in question. When interpreting serialized data,
 * use the lookup appropriate to the field's format.
 * {@snippet :
 * import com.approok.core.type.ConnectionSide;
 * import com.approok.core.type.QueueEntryStatus;
 *
 * ConnectionSide side = ConnectionSide.of("client");
 * QueueEntryStatus status = QueueEntryStatus.valueOf("NEW");
 * }
 */
package com.approok.core.type;
