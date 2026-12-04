package com.approok.management;

import static com.approok.management.ManagementUserRepository.ADMIN_AUTHORITY;

import com.approok.core.json.JsonObject;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Read-only map cache inventory and replication diagnostics. */
@Service(rootPath = "caches", version = "1.0.0")
public class ControllerCaches extends AbstractController {

	/** Creates the controller for cache inspection routes. */
	public ControllerCaches() {
	}

	/**
	 * Returns cache summaries from the currently known members.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "list", authorities = ADMIN_AUTHORITY)
	public void list(HttpRoutingContext context) {
		new CacheInspection(application()).inspect(null).thenAccept(inventory ->
				respond(context, HttpResponseStatus.OK, inventory.envelope().put("caches", inventory.summaries())));
	}

	/**
	 * Returns the specified cache with independently measured per-node counts.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "detail", authorities = ADMIN_AUTHORITY)
	public void detail(HttpRoutingContext context) {
		String id = context.request().getParam("id");
		CacheInspection.Selection selection = CacheInspection.Selection.parse(id);
		if (selection == null) {
			respond(context, HttpResponseStatus.BAD_REQUEST, new JsonObject().put("error", "invalid_cache_id"));
			return;
		}
		new CacheInspection(application()).inspect(selection).thenAccept(inventory -> {
			JsonObject cache = inventory.describe(id, true);
			JsonObject response = inventory.envelope();
			if (cache != null) {
				respond(context, HttpResponseStatus.OK, response.put("cache", cache));
			} else if (inventory.partial()) {
				respond(context, HttpResponseStatus.SERVICE_UNAVAILABLE, response.put("error", "cache_observation_incomplete"));
			} else {
				respond(context, HttpResponseStatus.NOT_FOUND, response.put("error", "cache_not_found"));
			}
		});
	}

	private static void respond(HttpRoutingContext context, HttpResponseStatus status, JsonObject response) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		HttpUtil.endResponse(context.response(), status, response);
	}
}
