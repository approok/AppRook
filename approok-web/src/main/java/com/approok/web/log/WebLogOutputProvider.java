package com.approok.web.log;

import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.log.LogOutputConfig;
import com.approok.core.log.LogOutputProvider;
import com.approok.core.utils.WiUUID;
import com.approok.core.worker.QueueWorker;
import com.approok.core.worker.QueueWorkerExecution;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.DefaultHttpResponseBodyHandler;
import com.approok.web.http.client.HttpClient;
import com.approok.web.http.client.HttpClientRequest;

import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpScheme;

/**
 * This class is WiLabs Web (Http/s) implementation of {@link LogOutputProvider}
 * for the WiLabs LoggerService REST log receiver or any other Http/s log
 * receivers
 * 
 * @author muharrem ugurelli
 *
 */
public class WebLogOutputProvider implements LogOutputProvider {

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
		REQUEST_QUEUE_WORKER_NAME = "LOGGER-WEB-API-LOG-PROVIDER-RQ";
		mHttpClientConfig = new HttpClientConfig();
		mHandlers = new ConcurrentHashMap<>();

		try {
			URL oUrl = new URL(getConfig().getLogCollectorUrl());
			HttpScheme httpScheme = HttpScheme.HTTPS.name().toString().equals(oUrl.getProtocol().toString())
					? HttpScheme.HTTPS
					: HttpScheme.HTTP;
			mHttpClientConfig.setSsl(httpScheme == HttpScheme.HTTPS);
			mRequestQueue = QueueWorker.create(context, REQUEST_QUEUE_WORKER_NAME, 1, 1000, 5, false);
			mRequestQueue.build(hndlrBld -> {
				hndlrBld.setOnExecute(new Handler<QueueWorkerExecution<WebLogRequestQueueEntry>>() {
					@Override
					public void handle(QueueWorkerExecution<WebLogRequestQueueEntry> event) {

						sendLogToCollector(event);
					}
				});
				hndlrBld.exucute();
			});
		} catch (Exception e) {
			e.printStackTrace();
		}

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
            HttpClient client = new HttpClient(getContext(), mHttpClientConfig);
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
        Promise<Void> result = Promise.promise();
        try {
            if (!canBeWritten(log)) { result.tryComplete(); return result; }
            JsonObject logObject = log.toJson();
            String sourceHost = context.cluster() == null ? null
                    : context.getDiscoveryAddress() != null ? context.getDiscoveryAddress().host()
                    : context.getComAddress() != null ? context.getComAddress().host() : null;
            logObject.put("sourceHost", sourceHost).put("sourceName", context.name()).put("logLevel", log.getLogLevel());
            WebLogRequestQueueEntry entry;
            synchronized (logQueue) {
                logQueue.put(WiUUID.randomUUID().toString(), logObject);
                if (logQueue.size() < getConfig().getBatchLogSize()) {
                    result.tryComplete(); // Accepted into the local batch buffer.
                    return result;
                }
                entry = new WebLogRequestQueueEntry();
                entry.setLogs(new ArrayList<>(logQueue.values()));
                logQueue.clear();
            }
            mHandlers.put(entry.getId(), result);
            try {
                getContext().queueManager().addQueueEntries(REQUEST_QUEUE_WORKER_NAME, entry).onFailure(error -> {
                    if (mHandlers.remove(entry.getId(), result)) result.tryFail(error);
                });
            } catch (Exception error) {
                mHandlers.remove(entry.getId(), result);
                result.tryFail(error);
            }
        } catch (Exception error) { result.tryFail(error); }
        return result;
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
