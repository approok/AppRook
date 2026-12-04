package com.approok.management;

import java.io.IOException;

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

/** Admin-only node resource history by runtime node identity. */
@Service(rootPath = "nodes", version = "1.0.0")
public class ControllerResourceHistory extends AbstractController {
	private final ResourceHistoryService service;

	ControllerResourceHistory(ResourceHistoryService service) { this.service = service; }

	/**
	 * Returns JVM and host resource history or the available sources and resolutions.
	 *
	 * @param context the request carrying the time range and the response to write
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "resource-history", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void history(HttpRoutingContext context) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		if (service == null) {
			HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, new JsonObject().put("enabled", false));
			return;
		}
		application().runOnWorker(ignored -> {
			try {
				String id = context.request().getParam("nodeId");
				String from = context.request().getParam("fromMs");
				String to = context.request().getParam("toMs");
				String width = context.request().getParam("resolutionSeconds");
				boolean range = from != null || to != null || width != null;
				var result = service.query(id, range ? Long.parseLong(from) : null, range ? Long.parseLong(to) : null,
						range ? Integer.parseInt(width) : null);
				HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, Json.encode(result));
			} catch (IllegalArgumentException invalid) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.BAD_REQUEST, new JsonObject().put("error", "invalid_resource_history_range"));
			} catch (IOException | RuntimeException failed) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.SERVICE_UNAVAILABLE, new JsonObject().put("error", "resource_history_unavailable"));
			}
		});
	}
}
