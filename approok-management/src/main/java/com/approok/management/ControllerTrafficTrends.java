package com.approok.management;

import java.io.IOException;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.traffic.TrafficTrendCounters.Metric;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Management-only queries over committed traffic trend partitions. */
@Service(rootPath = "traffic", version = "1.0.0")
public class ControllerTrafficTrends extends AbstractController {
	private final TrafficTrendService trends;

	ControllerTrafficTrends(TrafficTrendService trends) { this.trends = trends; }

	/**
	 * Returns an aligned, half-open UTC range at one configured resolution.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "trends", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void trends(HttpRoutingContext context) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		application().runOnWorker(ignored -> {
			try {
				long from = Long.parseLong(context.request().getParam("fromMs"));
				long to = Long.parseLong(context.request().getParam("toMs"));
				int resolution = Integer.parseInt(context.request().getParam("resolutionSeconds"));
				String source = context.request().getParam("sourceNodeId");
				String metric = context.request().getParam("metric");
				Metric selected = metric == null ? null : Metric.valueOf(metric);
				if (selected == Metric.HTTP_PERFORMANCE || selected == Metric.EVENTBUS_PERFORMANCE)
					throw new IllegalArgumentException("Use HTTP, EVENTBUS, TCP or GATEWAY_REQUESTS");
				HttpUtil.endResponse(context.response(), HttpResponseStatus.OK,
						Json.encode(trends.query(from, to, resolution, source, selected)));
			} catch (IllegalArgumentException badQuery) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.BAD_REQUEST,
						new JsonObject().put("error", "invalid_trend_range").put("detail", badQuery.getMessage()));
			} catch (IOException failure) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.SERVICE_UNAVAILABLE,
						new JsonObject().put("error", "traffic_trend_store_unavailable"));
			}
		});
	}
}
