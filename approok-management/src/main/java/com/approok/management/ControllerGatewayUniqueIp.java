package com.approok.management;

import java.time.DateTimeException;
import java.util.Locale;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.traffic.GatewaySourceHistory.Grain;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Admin-only calendar estimates for the cluster or a selected Gateway. */
@Service(rootPath = "traffic", version = "1.0.0")
public class ControllerGatewayUniqueIp extends AbstractController {
	private final GatewayUniqueIpService service;

	ControllerGatewayUniqueIp(GatewayUniqueIpService service) { this.service = service; }

	/**
	 * Returns the requested gateway source-address estimate or the supported reporting options.
	 *
	 * @param context the request carrying the selection and the response to write
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "unique-ip", authorities = ManagementUserRepository.ADMIN_AUTHORITY)
	public void uniqueIp(HttpRoutingContext context) {
		context.response().headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		application().runOnWorker(ignored -> {
			try {
				String granularity = context.request().getParam("grain");
				if (granularity == null) throw new IllegalArgumentException("grain is required");
				var result = service.query(Grain.valueOf(granularity.toUpperCase(Locale.ROOT)),
						context.request().getParam("period"), context.request().getParam("gatewayId"));
				HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, new JsonObject(Json.encode(result)).put("timeZone", service.timeZone()));
			} catch (IllegalArgumentException | DateTimeException invalid) {
				HttpUtil.endResponse(context.response(), HttpResponseStatus.BAD_REQUEST,
						new JsonObject().put("error", "invalid_unique_ip_period"));
			}
		});
	}
}
