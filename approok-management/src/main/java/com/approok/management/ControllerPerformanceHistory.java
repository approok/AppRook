package com.approok.management;

import java.io.IOException;
import java.util.concurrent.RejectedExecutionException;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.traffic.PerformanceTrendCounters.Protocol;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Serves HTTP and event bus performance history to Management clients. Use the resource endpoint
 * to inspect one listener or topic.
 */
@Service(rootPath = "traffic", version = "1.0.0")
public class ControllerPerformanceHistory extends AbstractController {
	private final PerformanceHistoryService history;

	ControllerPerformanceHistory(PerformanceHistoryService history) { this.history = history; }

	/**
	 * Returns performance capabilities or closed history buckets for the selected protocol and time
	 * range.
	 *
	 * @param context the request carrying the filters and the response to write
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "performance", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void performance(HttpRoutingContext context) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		if (history == null) {
			HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, new JsonObject().put("enabled", false));
			return;
		}
		application().runOnWorker(ignored -> {
			try {
				String protocol = context.request().getParam("protocol");
				String from = context.request().getParam("fromMs");
				String to = context.request().getParam("toMs");
				String resolution = context.request().getParam("resolutionSeconds");
				String source = context.request().getParam("sourceNodeId");
				Object result;
				if (protocol == null && from == null && to == null && resolution == null && source == null) {
					result = history.capabilities();
				} else {
					if (protocol == null) throw new IllegalArgumentException("Select HTTP or EVENTBUS");
					result = history.query(Long.parseLong(from), Long.parseLong(to), Integer.parseInt(resolution), source, Protocol.valueOf(protocol));
				}
				HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, Json.encode(result));
			} catch (IllegalArgumentException invalid) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.BAD_REQUEST, new JsonObject().put("error", "invalid_performance_range"));
			} catch (IOException failure) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.SERVICE_UNAVAILABLE, new JsonObject().put("error", "performance_history_unavailable"));
			}
		});
	}

	/**
	 * Returns capabilities or retained performance measurements for a listener or topic.
	 *
	 * @param context the request carrying the resource selection and the response to write
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "resource-performance", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void resourcePerformance(HttpRoutingContext context) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		var resources = history == null ? null : history.resources();
		if (resources == null) {
			HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, new JsonObject().put("enabled", false));
			return;
		}
		try {
			application().runOnWorker(ignored -> {
				try {
					var request = context.request();
					String protocol = request.getParam("protocol"), source = request.getParam("sourceNodeId");
					String listener = request.getParam("listenerId"), historyKey = request.getParam("historyKey");
					String topic = request.getParam("topic"), from = request.getParam("fromMs");
					String to = request.getParam("toMs"), resolution = request.getParam("resolutionSeconds");
					Object result;
					if (protocol == null && source == null && listener == null && historyKey == null && topic == null
							&& from == null && to == null && resolution == null) {
						result = resources.capabilities();
					} else {
						if (protocol == null) throw new IllegalArgumentException("Select HTTP or EVENTBUS");
						result = resources.query(Protocol.valueOf(protocol), source, listener, historyKey, topic,
								Long.parseLong(from), Long.parseLong(to), Integer.parseInt(resolution));
					}
					HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, Json.encode(result));
				} catch (IllegalArgumentException invalid) {
					HttpUtil.endResponse(context.response(), HttpResponseStatus.BAD_REQUEST,
							new JsonObject().put("error", "invalid_resource_performance_range"));
				} catch (IOException failure) {
					resourceUnavailable(context);
				}
			});
		} catch (RejectedExecutionException stopped) {
			resourceUnavailable(context);
		}
	}

	private static void resourceUnavailable(HttpRoutingContext context) {
		HttpUtil.endResponse(context.response(), HttpResponseStatus.SERVICE_UNAVAILABLE,
				new JsonObject().put("error", "resource_performance_unavailable"));
	}
}
