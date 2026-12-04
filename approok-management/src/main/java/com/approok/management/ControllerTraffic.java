package com.approok.management;

import static com.approok.management.ManagementUserRepository.ADMIN_AUTHORITY;

import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Read-only cluster traffic observations. */
@Service(rootPath = "traffic", version = "1.0.0")
public class ControllerTraffic extends AbstractController {

	/** Creates the controller for live cluster traffic routes. */
	public ControllerTraffic() {
	}
	/**
	 * Collects recent directional links and gateway ingress groups from the current membership.
	 *
	 * @param context the AppRook runtime context
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "snapshot", authorities = ADMIN_AUTHORITY)
	public void snapshot(HttpRoutingContext context) {
		new TrafficInspection(application()).snapshot().thenAccept(result -> {
			context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
			HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, result);
		});
	}
}
