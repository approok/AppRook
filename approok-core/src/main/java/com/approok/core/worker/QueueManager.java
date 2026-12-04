package com.approok.core.worker;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.eventbus.EventBusMessage;

/**
 * Routes add, remove and clear requests to a named worker through the context's event
 * bus. Observe a returned future for acknowledgement or failure.
 * @author muharrem ugurelli
 */
public class QueueManager {

	/** Queue cache suffux. */
	public static final String QUEUE_CACHE_SUFFUX = "-QUEUE-CACHE";
	/** Queue cache metric suffux. */
	public static final String QUEUE_CACHE_METRIC_SUFFUX = "-QUEUE-WORKER-METRICS";
	/** Queue consumer add entry suffux. */
	public static final String QUEUE_CONSUMER_ADD_ENTRY_SUFFUX = "-QUEUE-CONSUMER-ADD-ENTRY-SUFFUX";
	/** Queue consumer remove entry suffux. */
	public static final String QUEUE_CONSUMER_REMOVE_ENTRY_SUFFUX = "-QUEUE-CONSUMER-REMOVE-ENTRY-SUFFUX";
	/** Queue consumer clear suffux. */
	public static final String QUEUE_CONSUMER_CLEAR_SUFFUX = "-QUEUE-CONSUMER-CLEAR-SUFFUX";
	private final Context context;
	private final Set<QueueWorker<?>> workers = ConcurrentHashMap.newKeySet();

	void register(QueueWorker<?> worker) {
		var executor = worker.getWorkerEventLoopGroup();
		if (executor != null && !executor.isShuttingDown() && workers.add(worker)) {
			executor.terminationFuture().addListener(ignored -> unregister(worker));
		}
	}

	void unregister(QueueWorker<?> worker) {
		workers.remove(worker);
	}

	List<QueueWorker<?>> workers() {
		return workers.stream().filter(worker -> !worker.getWorkerEventLoopGroup().isShuttingDown()).toList();
	}

	Iterable<QueueWorker<?>> registeredWorkers() { return workers; }

	/**
	 * A queue job contract from a local worker registration.
	 *
	 * @param workerName the name of the queue worker
	 * @param jobType the queue job type
	 * @param document the documentation attached to the route or handler
	 */
	public record QueueDocument(String workerName, String jobType, ChannelDocument document) {}

	/** {@return the documented job types of active local workers} */
	public List<QueueDocument> queueDocuments() {
		return workers().stream()
				.flatMap(worker -> worker.documents().entrySet().stream().map(entry ->
						new QueueDocument(worker.getName(), entry.getKey(), entry.getValue())))
				.sorted(Comparator.comparing(QueueDocument::workerName).thenComparing(QueueDocument::jobType))
				.toList();
	}

	/**
	 * Sends an entry to the named worker's add topic.
	 * @param workerName worker that owns the queue
	 * @param entry queue entry to submit
	 * @return acknowledgement future, successful with a null value
	 */
	public Future<Integer> addQueueEntries(String workerName, AbstractQueueEntry entry) {
		Promise<Integer> promise = Promise.promise();
		getContext().eventBus().request(
				new EventBusMessage(entry).setTopic(workerName + QUEUE_CONSUMER_ADD_ENTRY_SUFFUX), hndlrReq -> {
					if (hndlrReq.succeeded()) {
						promise.tryComplete();
					} else {
						promise.tryFail(hndlrReq.cause());
					}

				});

		return promise.future();

	}

	/**
	 * Asks the named worker to remove one entry.
	 * @param workerName worker that owns the queue
	 * @param entry entry to remove
	 * @return acknowledgement future, successful with a null value
	 */
	public Future<Boolean> removeQueueEntries(String workerName, AbstractQueueEntry entry) {
		Promise<Boolean> promise = Promise.promise();
		getContext().eventBus().request(
				new EventBusMessage(entry).setTopic(workerName + QUEUE_CONSUMER_REMOVE_ENTRY_SUFFUX), hndlrReq -> {
					if (hndlrReq.succeeded()) {
						promise.tryComplete();
					} else {
						promise.tryFail(hndlrReq.cause());
					}
				});
		return promise.future();
	}

	/**
	 * Asks the named worker to clear its queue.
	 * @param workerName worker that owns the queue
	 * @return acknowledgement future
	 */
	public Future<Void> removeQueueEntries(String workerName) {
		Promise<Void> promise = Promise.promise();
		getContext().eventBus().request(workerName + QUEUE_CONSUMER_CLEAR_SUFFUX, "", hndlrReq -> {
			if (hndlrReq.succeeded()) {
				promise.tryComplete();
			} else {
				promise.tryFail(hndlrReq.cause());
			}
		});
		return promise.future();
	}

	/**
	 * Creates a queue manager with the supplied context.
	 *
	 * @param context context for this operation
	 */
	public QueueManager(Context context) {
		this.context = context;

	}

	/** {@return the context} */
	public Context getContext() {
		return context;
	}

}
