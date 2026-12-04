package com.approok.test;

import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServerResponse;

import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * REST controller for exercising route registration, authority rules and request inspection.
 * Use synthetic request values because some handlers echo or print request metadata.
 */
@Service(rootPath = "test")
public class TestController extends AbstractController {

	/** Creates a test controller with default field values. */
	public TestController() {
	}

	/**
	 * Sends an example response from the route with method, path, specific and user role authorities.
	 *
	 * @param routingContext request and response for the matched route
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "data", authorities = "ROLE:demo-viewer,ROLE:demo-operator")
	public void getData(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();


		HttpUtil.endResponse(response, HttpResponseStatus.OK, "Demo role check passed");
	}

	/**
	 * Prints request parameters and authentication context, then completes the example response.
	 * The routing context must contain an {@code auth} value.
	 *
	 * @param routingContext authenticated request and response
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "data3", authorities = "ROLE:demo-admin")
	public void getData3(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();

		HttpUtil.endResponse(response, HttpResponseStatus.OK, "Demo admin role check passed");
	}

	/**
	 * Echoes request parameters, headers and body in a diagnostic response.
	 *
	 * @param routingContext request and response for the matched route
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "get")
	public void getData2(HttpRoutingContext routingContext) {
		HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.OK, "GET example");
	}
	

	/**
	 * Prints query parameters and returns a diagnostic response with request metadata.
	 *
	 * @param routingContext request and response for the matched route
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "getUser")
	public void get2(HttpRoutingContext routingContext) {
		HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.OK, "Alternate GET example");
	}

	/**
	 * Prints uploaded file metadata and echoes the submitted body.
	 *
	 * @param routingContext request and response for the matched route
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "post")
	public void post(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();

		
		HttpUtil.endResponse(response, HttpResponseStatus.OK, "Example request: " + routingContext.request().getBody());
	}

	/**
	 * Reads and echoes the request's {@code files} header.
	 *
	 * @param routingContext request and response for the matched route
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "sendFile")
	public void sendFile(HttpRoutingContext routingContext) {
		HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.OK,
				"Example label: " + routingContext.request().getHeader("X-Example-Label"));
	}
}
