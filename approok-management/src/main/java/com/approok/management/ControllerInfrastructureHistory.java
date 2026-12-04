package com.approok.management;

import java.io.IOException;

import com.approok.cache.InfrastructureHistorySampler.Kind;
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

/**
 * Serves queue and cache history to Management clients. The endpoint also exposes the available
 * resources and resolutions before a client requests a time range.
 */
@Service(rootPath = "infrastructure", version = "1.0.0")
public class ControllerInfrastructureHistory extends AbstractController {
	private final InfrastructureHistoryService history;

	ControllerInfrastructureHistory(InfrastructureHistoryService history) { this.history = history; }

	/**
	 * Returns capabilities for the selected resource kind or readings for the requested resource and
	 * time range.
	 *
	 * @param context the request carrying the selection and the response to write
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "history", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void history(HttpRoutingContext context) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		if (history == null) {
			HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, new JsonObject().put("enabled", false));
			return;
		}
		application().runOnWorker(ignored -> {
			try {
				String family = context.request().getParam("kind");
				if (family == null) throw new IllegalArgumentException("Select QUEUE or CACHE");
				Kind kind = Kind.valueOf(family);
				String id = context.request().getParam("id");
				String from = context.request().getParam("fromMs");
				String to = context.request().getParam("toMs");
				String resolution = context.request().getParam("resolutionSeconds");
				Object response = id == null && from == null && to == null && resolution == null ? history.capabilities(kind)
						: history.query(kind, id, Long.parseLong(from), Long.parseLong(to), Integer.parseInt(resolution));
				HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, Json.encode(response));
			} catch (IllegalArgumentException invalid) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.BAD_REQUEST, new JsonObject().put("error", "invalid_infrastructure_history_range"));
			} catch (IOException unavailable) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.SERVICE_UNAVAILABLE, new JsonObject().put("error", "infrastructure_history_unavailable"));
			}
		});
	}
}
