package com.approok.management;

import java.util.Objects;

import com.approok.cache.Cache;
import com.approok.cache.query.eval.ResultEntry;
import com.approok.cache.query.expr.Q;
import com.approok.cache.query.model.SortDir;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.AppRookTelemetryJson;
import com.approok.core.telemetry.WiTelemetryMessage;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpResponseStatus;

/** Exposes telemetry keys and recent records. */
@Service(rootPath = "telemetry", version = "0.0.1")
public class ControllerTelemetry extends AbstractController {
	static final int DEFAULT_LATEST = 200;
	static final int MAX_LATEST = 2000;

	private final TelemetryRetention retention;

	/** Creates a controller telemetry with default field values. */
	public ControllerTelemetry() {
		this(TelemetryRetention.resolve(null, new ManagementConfig()));
	}

	ControllerTelemetry(TelemetryRetention retention) {
		this.retention = retention;
	}

	/**
	 * Lists available telemetry keys.
	 * @param rc incoming request and its response
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "keys", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void keys(HttpRoutingContext rc) {
		try {
			Cache<WiTelemetryMessage> cache = application().caching().cache(AppRookTelemetryCollectorService.CACHE_TELEMETRY_MESSAGES);
			if (cache == null) {
				HttpUtil.endResponse(rc.response(), HttpResponseStatus.OK, new JsonArray().encode());
				return;
			}

			cache.getAll(ar -> {
				try {
					JsonArray keys = new JsonArray();
					if (ar.succeeded() && ar.result() != null) {
						for (var e : ar.result()) {
							keys.add(String.valueOf(e.getKey()));
						}
					}
					HttpUtil.endResponse(rc.response(), HttpResponseStatus.OK, keys.encode());
				} catch (Exception e) {
					HttpUtil.endResponse(rc.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR,
							new JsonObject().put("status", "failed").put("cause", e.getMessage()).encode());
				}
			});
		} catch (Exception e) {
			HttpUtil.endResponse(rc.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR,
					new JsonObject().put("status", "failed").put("cause", e.getMessage()).encode());
		}
	}

	/**
	 * Returns the latest telemetry records requested by the caller.
	 * @param rc incoming request and its response
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "latest", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void latest(HttpRoutingContext rc) {
		try {
			int limit = DEFAULT_LATEST;
			try {
				String l = rc.request().getParam("limit");
				if (l != null) {
					limit = Integer.parseInt(l);
				}
			} catch (Exception ignore) {
			}
			limit = Math.clamp(limit, 1, Math.min(MAX_LATEST, retention.maxRecords()));

			Cache<WiTelemetryMessage> cache = application().caching().cache(AppRookTelemetryCollectorService.CACHE_TELEMETRY_MESSAGES);
			if (cache == null) {
				HttpUtil.endResponse(rc.response(), HttpResponseStatus.OK, new JsonArray().encode());
				return;
			}

			var query = Q.val("timestamp").gte(retention.cutoff()).end()
					.orderBy(Q.orderBy("timestamp", SortDir.DESC), Q.orderByKey(null, SortDir.ASC))
					.limit(limit);
			cache.query(query, ar -> {
				try {
					if (ar.failed() || ar.result() == null || ar.result().getEntries() == null) {
						HttpUtil.endResponse(rc.response(), HttpResponseStatus.OK, new JsonArray().encode());
						return;
					}

					var messages = ar.result().getEntries().stream().map(ResultEntry::getValue)
							.filter(Objects::nonNull).toList();
					HttpUtil.endResponse(rc.response(), HttpResponseStatus.OK,
							AppRookTelemetryJson.encodeMessages(messages));
				} catch (Exception e) {
					HttpUtil.endResponse(rc.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR,
							new JsonObject().put("status", "failed").put("cause", e.getMessage()).encode());
				}
			});
		} catch (Exception e) {
			HttpUtil.endResponse(rc.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR,
					new JsonObject().put("status", "failed").put("cause", e.getMessage()).encode());
		}
	}
}
