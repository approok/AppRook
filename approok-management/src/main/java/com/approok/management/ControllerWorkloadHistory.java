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

/** Admin-only retained workload rates for a node and an optional resource. */
@Service(rootPath = "nodes", version = "1.0.0")
public class ControllerWorkloadHistory extends AbstractController {
	private final WorkloadHistoryService history;

	ControllerWorkloadHistory(WorkloadHistoryService history) {
		this.history = history;
	}

	/**
	 * Returns workload history or the available workload reporting options.
	 *
	 * @param context the request carrying the selection and the response to write
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "workload-history", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void history(HttpRoutingContext context) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		if (history == null) {
			HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, new JsonObject().put("enabled", false));
			return;
		}
		application().runOnWorker(ignored -> {
			try {
				var request = context.request();
				String node = request.getParam("nodeId");
				String from = request.getParam("fromMs");
				String to = request.getParam("toMs");
				String resolution = request.getParam("resolutionSeconds");
				String kind = request.getParam("kind");
				String key = request.getParam("key");
				String historyKey = request.getParam("historyKey");
				Object result = node == null && from == null && to == null && resolution == null && kind == null && key == null && historyKey == null
						? history.capabilities()
						: history.query(node, Long.parseLong(from), Long.parseLong(to), Integer.parseInt(resolution), kind, key, historyKey);
				HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, Json.encode(result));
			} catch (IllegalArgumentException invalid) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.BAD_REQUEST, new JsonObject().put("error", "invalid_workload_history_range"));
			} catch (IOException failure) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.SERVICE_UNAVAILABLE, new JsonObject().put("error", "workload_history_unavailable"));
			}
		});
	}
}
