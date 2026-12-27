package com.approok.management;


import com.approok.cache.Cache;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.expr.Q;
import com.approok.cache.query.model.SortDir;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.AppRookClusterTelemetryProducer;
import com.approok.core.telemetry.WiTelemetryMessage;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Exposes current cluster topology and the legacy telemetry overview. */
@Service(rootPath = "cluster", version = "0.0.1")
public class ControllerClusterTelemetry extends AbstractController {

	/** Creates a controller cluster telemetry with default field values. */
	public ControllerClusterTelemetry() {
	}

	/**
	 * Returns membership and communication links as observed by the management node.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "topology", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void topology(HttpRoutingContext context) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, new ClusterInspection(application()).topology());
	}

	/**
	 * Produces the available cluster overview.
	 * @param rc incoming request and its response
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "overview", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void overview(HttpRoutingContext rc) {
		try {
			Cache<WiTelemetryMessage> cache = application().caching()
					.cache(AppRookTelemetryCollectorService.CACHE_TELEMETRY_MESSAGES);
			if (cache == null) {
				HttpUtil.endResponse(rc.response(), HttpResponseStatus.OK,
						new JsonObject().put("status", "ok").put("data", new JsonObject()).encode());
				return;
			}

			CacheQuery q = Q.val("id").eq(AppRookClusterTelemetryProducer.TELEMETRY_ID)
					.end()
					.orderBy(Q.orderBy("timestamp", SortDir.DESC))
					.limit(1);

			cache.query(q, ar -> {
				try {
					JsonObject out = new JsonObject();
					out.put("status", "ok");
					if (ar.failed() || ar.result() == null || ar.result().getEntries() == null
							|| ar.result().getEntries().isEmpty()) {
						out.put("data", new JsonObject());
						HttpUtil.endResponse(rc.response(), HttpResponseStatus.OK, out.encode());
						return;
					}

					WiTelemetryMessage last = ar.result().getEntries().get(0).getValue();
					JsonObject payload = last != null ? last.getPayload() : null;
					out.put("data", payload != null ? payload : new JsonObject());
					HttpUtil.endResponse(rc.response(), HttpResponseStatus.OK, out.encode());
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
