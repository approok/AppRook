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

/** Read-only EventBus consumer inventory and traffic measurements. */
@Service(rootPath = "consumers", version = "1.0.0")
public class ControllerConsumers extends AbstractController {

	/** Creates the controller for event bus consumer inspection routes. */
	public ControllerConsumers() {
	}
	/**
	 * Lists observed topics with their bound nodes and traffic totals.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "list", authorities = ADMIN_AUTHORITY)
	public void list(HttpRoutingContext context) {
		new ConsumerInspection(application()).inspect(null).thenAccept(inventory ->
				respond(context, HttpResponseStatus.OK, inventory.envelope().put("consumers", inventory.summaries())));
	}

	/**
	 * Returns the selected topic, with metrics for each node and consumer registration.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "detail", authorities = ADMIN_AUTHORITY)
	public void detail(HttpRoutingContext context) {
		String topic = context.request().getParam("topic");
		if (topic == null) {
			respond(context, HttpResponseStatus.BAD_REQUEST, new JsonObject().put("error", "topic_required"));
			return;
		}
		new ConsumerInspection(application()).inspect(topic).thenAccept(inventory -> {
			JsonObject consumer = inventory.describe(topic, true);
			JsonObject response = inventory.envelope();
			if (consumer != null) {
				respond(context, HttpResponseStatus.OK, response.put("consumer", consumer));
			} else if (inventory.partial()) {
				respond(context, HttpResponseStatus.SERVICE_UNAVAILABLE, response.put("error", "consumer_observation_incomplete"));
			} else {
				respond(context, HttpResponseStatus.NOT_FOUND, response.put("error", "consumer_not_found"));
			}
		});
	}

	private static void respond(HttpRoutingContext context, HttpResponseStatus status, JsonObject response) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		HttpUtil.endResponse(context.response(), status, response);
	}
}
