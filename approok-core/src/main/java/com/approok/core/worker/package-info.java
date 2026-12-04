/**
 * Queues work through named worker services on the event bus. Submit a queue entry
 * through {@link com.approok.core.worker.QueueManager} and check the completion state
 * for the service's acknowledgement.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.core.worker.AbstractQueueEntry;
 *
 * static void enqueue(Context context, String workerName, String jobId) {
 *     context.queueManager().addQueueEntries(workerName, AbstractQueueEntry.create(jobId))
 *             .onFailure(error -> context.logger().error(error));
 * }
 * }
 */
package com.approok.core.worker;
