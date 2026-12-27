package com.approok.web.log;

import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.log.LogOutputConfig;
import com.approok.core.log.DrainableLogOutputProvider;
import com.approok.core.log.LogOutputProvider;
import com.approok.core.utils.AppRookUUID;
import com.approok.core.worker.QueueWorker;
import com.approok.core.worker.QueueWorkerExecution;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.DefaultHttpResponseBodyHandler;
import com.approok.web.http.client.HttpClient;
import com.approok.web.http.client.HttpClientRequest;

import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpScheme;

/**
 * Sends log entries over HTTP or HTTPS to the AppRook log service or another log receiver.
 * 
 * @author muharrem ugurelli
 *
 */
public class WebLogOutputProvider implements DrainableLogOutputProvider {
    private static final long DRAIN_TIMEOUT_SECONDS = 5;
    private final Object lifecycle = new Object();
    private final Promise<Void> ready = Promise.promise();
    private Promise<Void> closed;
    private volatile boolean workerStopping;


	private Context context;

	private WebLogOutputConfig config;

	private QueueWorker<WebLogRequestQueueEntry> mRequestQueue;

	private ConcurrentHashMap<String, JsonObject> logQueue;

	/** Request queue worker name. */
	protected final String REQUEST_QUEUE_WORKER_NAME;

	/** HTTP client configuration. */
	protected HttpClientConfig mHttpClientConfig;

	/** Handlers. */
	protected Map<String, Promise<Void>> mHandlers;

	/** Msend in process. */
	protected AtomicBoolean msendInProcess = new AtomicBoolean(false);

	/**
	 * Creates a web log output provider with the supplied hosting AppRook context, configuration and handler.
	 *
	 * @param context hosting AppRook context
	 * @param config settings to use
	 * @param handler callback that receives the completion outcome
	 */
	public WebLogOutputProvider(Context context, WebLogOutputConfig config, Handler<AsyncResult<Void>> handler) {
		this.setContext(context);
		this.config(config);
		setLogQueue(new ConcurrentHashMap<String, JsonObject>()); 
		REQUEST_QUEUE_WORKER_NAME = "LOGGER-WEB-API-LOG-PROVIDER-RQ-" + AppRookUUID.randomUUID();
		mHttpClientConfig = new HttpClientConfig();
		mHandlers = new ConcurrentHashMap<>();

		try {
			URL url = new URL(getConfig().getLogCollectorUrl());
			mHttpClientConfig.setSsl(HttpScheme.HTTPS.name().toString().equals(url.getProtocol()));
			mRequestQueue = QueueWorker.create(context, REQUEST_QUEUE_WORKER_NAME, 1, 1000, 5, false);
			if (mRequestQueue == null) throw new IllegalStateException("Cannot create the WEB log worker");
			mRequestQueue.build(worker -> {
				synchronized (lifecycle) {
					if (workerStopping) {
						worker.dispose();
						return;
					}
					worker.setOnExecute(this::sendLogToCollector);
					worker.exucute();
				}
				ready.tryComplete();
			});
		} catch (Exception failure) {
			if (mRequestQueue != null) mRequestQueue.shutdownGracefully(0, 1, TimeUnit.SECONDS);
			ready.tryFail(failure);
		}
		if (handler != null) ready.onComplete(handler);
	}

    static Handler<Throwable> completionFor(Map<String, Promise<Void>> handlers,
            QueueWorkerExecution<WebLogRequestQueueEntry> entry) {
        return completionFor(handlers, entry, () -> {});
    }

    static Handler<Throwable> completionFor(Map<String, Promise<Void>> handlers,
            QueueWorkerExecution<WebLogRequestQueueEntry> entry, Runnable cleanup) {
        AtomicBoolean finished = new AtomicBoolean();
        return error -> {
            if (!finished.compareAndSet(false, true)) return;
            Promise<Void> result = handlers.remove(entry.getQueueEntry().getId());
            try {
                if (result != null) {
                    if (error == null) result.tryComplete();
                    else result.tryFail(error);
                }
            } finally {
                try { cleanup.run(); }
                finally { entry.release(); }
            }
        };
    }

    /**
     * Sends the message log to collector through the configured transport.
     *
     * @param entry entry for this operation
     */
    protected void sendLogToCollector(QueueWorkerExecution<WebLogRequestQueueEntry> entry) {
        java.util.concurrent.atomic.AtomicLong timer = new java.util.concurrent.atomic.AtomicLong(-1);
        java.util.concurrent.atomic.AtomicReference<HttpClient> activeClient = new java.util.concurrent.atomic.AtomicReference<>();
        Handler<Throwable> complete = completionFor(mHandlers, entry, () -> {
            if (timer.get() >= 0) getContext().cancel(timer.get());
            if (activeClient.get() != null) activeClient.get().close();
        });
        try {
            if (workerStopping) {
                complete.handle(new RejectedExecutionException("WEB log output has stopped"));
                return;
            }
            HttpClient client = new HttpClient(getContext(), mHttpClientConfig, mRequestQueue.getWorkerEventLoopGroup());
            activeClient.set(client);
            timer.set(getContext().timer(ignored -> complete.handle(new java.util.concurrent.TimeoutException(
                    "Log collector response did not complete")), Math.max(1L,
                    (long) mHttpClientConfig.getConnectTimeout() + mHttpClientConfig.getResponseTimeout())));
            client.onConnected(socket -> socket.onConnectionClosed(ignored -> complete.handle(
                    new java.io.IOException("Log collector connection closed"))));
            client.onExceptionCaught(complete);
            client.onConnectionClosed(ignored -> complete.handle(new java.io.IOException("Log collector connection closed")));
            URL url = new URL(getConfig().getLogCollectorUrl());
            int port = url.getPort() >= 0 ? url.getPort() : url.getDefaultPort();
            HttpClientRequest request = client.post(port, url.getHost(), url.getPath());
            if (getConfig().getUserName() != null)
                request.setBasicAuthenticationPrincipals(getConfig().getUserName(), getConfig().getPassword());
            request.go(new JsonArray(entry.getQueueEntry().getLogs())).onComplete(result -> {
                try {
                    if (result.failed()) { complete.handle(result.cause()); return; }
                    if (result.result().status().code() != HttpResponseStatus.OK.code()) {
                        complete.handle(new IllegalStateException(result.result().toString()));
                        return;
                    }
                    result.result().bodyHandler(new DefaultHttpResponseBodyHandler() {
                        @Override public void handle(Buffer body) {
                            try { complete.handle(null); }
                            finally { body.release(); }
                        }
                    });
                } catch (Exception error) { complete.handle(error); }
            });
        } catch (Exception error) { complete.handle(error); }
    }

    @Override
    public Future<Void> writeLog(Log log) {
        try {
            if (!canBeWritten(log)) return Future.succeededFuture();
            JsonObject logObject = log.toJson();
            String sourceHost = context.cluster() == null ? null
                    : context.getDiscoveryAddress() != null ? context.getDiscoveryAddress().host()
                    : context.getComAddress() != null ? context.getComAddress().host() : null;
            logObject.put("sourceHost", sourceHost).put("sourceName", context.name()).put("logLevel", log.getLogLevel());
            synchronized (lifecycle) {
                if (closed != null) return Future.failedFuture(new RejectedExecutionException("WEB log output is closing"));
                logQueue.put(AppRookUUID.randomUUID().toString(), logObject);
                if (logQueue.size() < getConfig().getBatchLogSize()) return Future.succeededFuture();
                return submitBuffered().future();
            }
        } catch (RuntimeException failure) {
            return Future.failedFuture(failure);
        }
    }

    // Submission and close share the same monitor, so the drain sees every accepted batch.
    private Promise<Void> submitBuffered() {
        var result = Promise.<Void>promise();
        var entry = new WebLogRequestQueueEntry();
        entry.setLogs(new ArrayList<>(logQueue.values()));
        logQueue.clear();
        mHandlers.put(entry.getId(), result);
        ready.onComplete(initialized -> {
            if (initialized.failed()) {
                failSubmission(entry, result, initialized.cause());
                return;
            }
            if (workerStopping) {
                failSubmission(entry, result, new RejectedExecutionException("WEB log output has stopped"));
                return;
            }
            try {
                context.queueManager().addQueueEntries(REQUEST_QUEUE_WORKER_NAME, entry)
                        .onFailure(failure -> failSubmission(entry, result, failure));
            } catch (RuntimeException failure) {
                failSubmission(entry, result, failure);
            }
        });
        return result;
    }

    private void failSubmission(WebLogRequestQueueEntry entry, Promise<Void> result, Throwable failure) {
        if (mHandlers.remove(entry.getId(), result)) result.tryFail(failure);
    }

    @Override
    public Future<Void> closeAsync() {
        List<Future<?>> pending = new ArrayList<>();
        synchronized (lifecycle) {
            if (closed != null) return closed.future();
            closed = Promise.promise();
            pending.addAll(mHandlers.values());
            if (!logQueue.isEmpty()) pending.add(submitBuffered());
        }
        Thread.startVirtualThread(() -> drainAndStop(pending));
        return closed.future();
    }

    private void drainAndStop(List<Future<?>> pending) {
        Throwable failure = null;
        try {
            var delivered = new CompletableFuture<AsyncResult<Object>>();
            Futures.join(pending.toArray(Future<?>[]::new)).onComplete(delivered::complete);
            failure = delivered.get(DRAIN_TIMEOUT_SECONDS, TimeUnit.SECONDS).cause();
        } catch (TimeoutException timeout) {
            failure = new TimeoutException("Timed out draining WEB logs");
        } catch (Exception interruptedOrFailed) {
            failure = interruptedOrFailed;
        }

        synchronized (lifecycle) {
            workerStopping = true;
        }
        if (mRequestQueue != null) {
            var group = mRequestQueue.getWorkerEventLoopGroup();
            var disposal = new AtomicReference<RuntimeException>();
            try {
                group.execute(() -> {
                    mRequestQueue.shutdownGracefully(0, 1, TimeUnit.SECONDS);
                    try {
                        if (mRequestQueue.getQueueCache().getCache() != null) mRequestQueue.dispose();
                    } catch (RuntimeException cleanupFailure) {
                        disposal.set(cleanupFailure);
                    }
                });
            } catch (RejectedExecutionException stopping) {
                mRequestQueue.shutdownGracefully(0, 1, TimeUnit.SECONDS);
            }
            try {
                group.terminationFuture().get(2, TimeUnit.SECONDS);
                if (failure == null) failure = disposal.get();
            } catch (Exception terminationFailure) {
                if (failure == null) failure = terminationFailure;
            }
        }
        if (failure == null) closed.tryComplete();
        else {
            Throwable outcome = failure;
            mHandlers.forEach((id, result) -> {
                if (mHandlers.remove(id, result)) result.tryFail(outcome);
            });
            closed.tryFail(outcome);
        }
    }

	@Override
	public LogOutputConfig config() {
		return config;
	}

	@Override
	public LogOutputProvider config(LogOutputConfig config) {
		this.config = (WebLogOutputConfig) config;
		return this;
	}

	/** {@return the configuration} */
	public WebLogOutputConfig getConfig() {
		return config;
	}

	/** {@return the hosting AppRook context} */
	public Context getContext() {
		return context;
	}

	/**
	 * Sets the hosting AppRook context.
	 *
	 * @param context hosting AppRook context
	 */
	public void setContext(Context context) {
		this.context = context;
	}

	/** {@return the log queue} */
	public ConcurrentHashMap<String, JsonObject> getLogQueue() {
		return logQueue;
	}

	/**
	 * Sets the log queue.
	 *
	 * @param logQueue new log queue
	 */
	public void setLogQueue(ConcurrentHashMap<String, JsonObject> logQueue) {
		this.logQueue = logQueue;
	}
}
