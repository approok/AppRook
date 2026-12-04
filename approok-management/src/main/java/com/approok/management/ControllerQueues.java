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

/** Read-only QueueCache and QueueWorker inventory. */
@Service(rootPath = "queues", version = "1.0.0")
public class ControllerQueues extends AbstractController {

	/** Creates the controller for queue inspection routes. */
	public ControllerQueues() {
	}
	/**
	 * Lists the observed queue caches and worker instances.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "list", authorities = ADMIN_AUTHORITY)
	public void list(HttpRoutingContext context) {
		new QueueInspection(application()).inspect(null).thenAccept(inventory ->
				respond(context, HttpResponseStatus.OK, inventory.envelope().put("queues", inventory.summaries())));
	}

	/**
	 * Returns the observed queue cache or worker instance identified by the inventory.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "detail", authorities = ADMIN_AUTHORITY)
	public void detail(HttpRoutingContext context) {
		String id = context.request().getParam("id");
		QueueInspection.Selection selection = QueueInspection.Selection.parse(id);
		if (selection == null) {
			respond(context, HttpResponseStatus.BAD_REQUEST, new JsonObject().put("error", "invalid_queue_id"));
			return;
		}
		new QueueInspection(application()).inspect(selection).thenAccept(inventory -> {
			JsonObject queue = inventory.detail(id);
			JsonObject response = inventory.envelope();
			if (queue != null) {
				respond(context, HttpResponseStatus.OK, response.put("queue", queue));
			} else if (inventory.partial()) {
				respond(context, HttpResponseStatus.SERVICE_UNAVAILABLE, response.put("error", "queue_observation_incomplete"));
			} else {
				respond(context, HttpResponseStatus.NOT_FOUND, response.put("error", "queue_not_found"));
			}
		});
	}

	private static void respond(HttpRoutingContext context, HttpResponseStatus status, JsonObject response) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		HttpUtil.endResponse(context.response(), status, response);
	}
}
