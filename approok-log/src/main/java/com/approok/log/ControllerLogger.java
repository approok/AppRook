package com.approok.log;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.approok.cache.CacheConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.type.LogLevel;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Adapts HTTP log ingestion and retrieval to the receiver and collector of a deployed
 * {@link LoggerApplication}. Register it on that application.
 */
@Service(rootPath = "", version = "2.0.4")
public class ControllerLogger extends AbstractController {

	/** Creates a controller logger with default field values. */
	public ControllerLogger() {
	}

	/** Cached. */
	protected boolean mCached = false;
	/** Start time. */
	protected long mStartTime = 0;
	/** End time. */
	protected long mEndTime = 0;
	/** Page size. */
	protected int mPageSize = 0;
	/** Identifier used to correlate related records. */
	protected String mTrackingId = "";
	/** Log level. */
	protected String mLogLevel = "";
	/** Cache configuration log. */
	protected CacheConfig< JsonObject> mCacheConfigLog;


	@Override
	public void deployed() {
		super.deployed();
		

	}

	/**
	 * Submits the JSON array in the request body to the log receiver. A valid batch returns HTTP 200
	 * with the submitted record count. Parsing and submission exceptions return HTTP 400.
	 *
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "addLog")
	public void addLog(HttpRoutingContext routingContext) {
		try {
			JsonArray logs = routingContext.getBody().toJsonArray();
			var logger = (LoggerApplication) application();
			String producerService = logger.oauthProducerService(authenticatedOAuthClient(routingContext));
			for (Object oLog : logs) {
				JsonObject jLog = new JsonObject((Map<String, Object>) oLog);
				Log log = Log.fromJson(jLog);
				if (producerService == null) {
					logger.getLogReceiver().insertLog(log);
				} else {
					logger.getLogReceiver().insertLog(log, producerService);
				}

			}
			HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.OK, logs.size() + " Logs inserted.");

		} catch (Exception e) {
			HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.BAD_REQUEST,
					e.getMessage());
		}
	}

	private static String authenticatedOAuthClient(HttpRoutingContext context) {
		// Only the OAuth resource server attaches this verified Client Credentials identity.
		var data = context.data();
		return data != null && data.get("oauthClientCredentialsId") instanceof String clientId ? clientId : null;
	}

	/**
	 * Returns log records as a JSON array. The request accepts {@code trackingId}, {@code source},
	 * {@code content}, comma-separated {@code levels}, {@code cached}, {@code system}, {@code page}
	 * (record count, default 100), and {@code time} (comma-separated epoch millisecond bounds).
	 * Malformed time or level values return HTTP 400. A reported collector failure returns HTTP 204.
	 *
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "allLogs")
	public void fetchLogs(HttpRoutingContext routingContext) {

		try {
			boolean cached = false;
			boolean system = false;
			int pageSize = 100;
			long startTime = -1;
			long endTime = -1;
			String trackingId = null;
			String source = null;
			String content = null;
			List<LogLevel> logLevels = null;

			trackingId = routingContext.request().params().get("trackingId");
			source = routingContext.request().params().get("source");
			content = routingContext.request().params().get("content");

			String rawLogLevels = routingContext.request().params().get("levels");

			if (rawLogLevels != null && !rawLogLevels.isBlank()) {
				for (String logLevel : rawLogLevels.split(",")) {
					if (logLevels == null) {
						logLevels = new ArrayList<LogLevel>();
					}
					try {
						logLevels.add(LogLevel.of(logLevel));
					} catch (Exception e) {
						HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.BAD_REQUEST,
								"Invalid log Level ->" + logLevel);
						return;
					}
				}
			}

			if (routingContext.request().params().containsKey("cached")) {
				cached = Boolean.valueOf(routingContext.request().params().get("cached").toLowerCase());
			}

			if (routingContext.request().params().containsKey("system")) {
				system = Boolean.valueOf(routingContext.request().params().get("system").toLowerCase());
			}

			if (routingContext.request().params().containsKey("page")) {
				try {
					pageSize = Integer.valueOf(routingContext.request().params().get("page"));
				} catch (Exception e) {
					pageSize = 100;
				}

			}
			String rawTimes = routingContext.request().params().get("time");
			if (rawTimes != null) {

				try {
					startTime = Long.valueOf(rawTimes.split(",")[0]);
					endTime = rawTimes.split(",").length == 1 ? -1 : Long.valueOf(rawTimes.split(",")[1]);
				} catch (Exception e) {
					HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.BAD_REQUEST,"Invalid Time Parameters : time->long,long");
					return;
				}

			}

			((LoggerApplication)application()).mLogCollector.fetchLogs(logLevels, trackingId, source, content, Arrays.asList(startTime, endTime), cached, system, pageSize, handlerFetch -> {
				if (handlerFetch.succeeded()) {
					HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.OK,
							handlerFetch.result());
				} else {
					HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.NO_CONTENT,
							handlerFetch.cause().getMessage());
				}
			});

		} catch (Exception e) {
			HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.BAD_REQUEST,
					e.getMessage());
		}

	}

}
