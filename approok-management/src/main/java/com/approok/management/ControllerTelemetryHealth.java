package com.approok.management;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Administrator-only telemetry collection, storage, producer health and effective settings. */
@Service(rootPath = "telemetry", version = "1.0.0")
public class ControllerTelemetryHealth extends AbstractController {
	private final TelemetryHealthService service;

	ControllerTelemetryHealth(TelemetryHealthService service) { this.service = service; }

	/**
	 * Returns the available telemetry state for the nodes visible to Management.
	 *
	 * @param context the request and response for the health report
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "health", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void health(HttpRoutingContext context) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		application().runOnWorker(ignored -> {
			try {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, Json.encode(service.snapshot()));
			} catch (RuntimeException failure) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.SERVICE_UNAVAILABLE,
						new JsonObject().put("error", "telemetry_health_unavailable"));
			}
		});
	}
}
