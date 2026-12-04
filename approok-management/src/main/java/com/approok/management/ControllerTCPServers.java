package com.approok.management;

import static com.approok.management.ManagementUserRepository.ADMIN_AUTHORITY;

import java.util.UUID;

import com.approok.core.json.JsonObject;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Read-only TCP listener inventory and traffic measurements. */
@Service(rootPath = "tcp-servers", version = "1.0.0")
public class ControllerTCPServers extends AbstractController {

	/** Creates the controller for TCP listener inspection routes. */
	public ControllerTCPServers() {
	}
	/**
	 * Lists each listener observed across the current membership.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "list", authorities = ADMIN_AUTHORITY)
	public void list(HttpRoutingContext context) {
		new TCPServerInspection(application()).inspect(null, null).thenAccept(inventory ->
				respond(context, HttpResponseStatus.OK, inventory.envelope().put("servers", inventory.servers())));
	}

	/**
	 * Returns a listener by the ID supplied by the list endpoint.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "detail", authorities = ADMIN_AUTHORITY)
	public void detail(HttpRoutingContext context) {
		String id = context.request().getParam("id");
		int separator = id == null ? -1 : id.lastIndexOf(':');
		if (separator <= 0 || !isListenerId(id.substring(separator + 1))) {
			respond(context, HttpResponseStatus.BAD_REQUEST, new JsonObject().put("error", "invalid_tcp_server_id"));
			return;
		}
		new TCPServerInspection(application()).inspect(id.substring(0, separator), id.substring(separator + 1))
				.thenAccept(inventory -> {
					JsonObject server = inventory.servers().streamAsJsonObject().findFirst().orElse(null);
					JsonObject response = inventory.envelope();
					if (server != null) {
						respond(context, HttpResponseStatus.OK, response.put("server", server));
					} else if (inventory.partial()) {
						respond(context, HttpResponseStatus.SERVICE_UNAVAILABLE,
								response.put("error", "tcp_server_observation_incomplete"));
					} else {
						respond(context, HttpResponseStatus.NOT_FOUND, response.put("error", "tcp_server_not_found"));
					}
				});
	}

	private static boolean isListenerId(String id) {
		try {
			return UUID.fromString(id).toString().equals(id);
		} catch (IllegalArgumentException ignored) {
			return false;
		}
	}

	private static void respond(HttpRoutingContext context, HttpResponseStatus status, JsonObject response) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		HttpUtil.endResponse(context.response(), status, response);
	}
}
