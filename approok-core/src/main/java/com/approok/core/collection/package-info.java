/**
 * Queues with runtime-selectable overflow handling. Choose an eviction or rejection
 * policy before offering elements. Use external coordination when several threads share a queue.
 * {@snippet :
 * import com.approok.core.collection.QueueList;
 * import com.approok.core.type.QueueCapacityMode;
 *
 * var queue = new QueueList<String>(2, QueueCapacityMode.HOLD_EXISTING);
 * queue.offer("first");
 * queue.offer("second");
 * boolean accepted = queue.offer("third"); // false
 * }
 */
package com.approok.core.collection;
