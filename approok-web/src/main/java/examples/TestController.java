package examples;

import com.approok.core.app.AppRookApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.DefaultHttpResponseBodyHandler;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServerResponse;
import com.approok.web.http.client.HttpClient;
import com.approok.web.http.client.HttpClientRequest;

import io.netty.handler.codec.http.DefaultHttpHeadersFactory;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Example REST controller used to exercise route registration and request handling. */
@Service(rootPath = "test")
public class TestController extends AbstractController {

	/** Creates a test controller with default field values. */
	public TestController() {
	}

	/**
	 * Returns the data.
	 *
	 * @param routingContext routing context for this operation
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "data", authorities = "method,path,specific:test,role:USER")
	public void getData(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();

		System.out.println(routingContext.request().params());

		HttpUtil.endResponse(response, HttpResponseStatus.OK, "secret data");

	}

	/**
	 * Returns the data3.
	 *
	 * @param routingContext routing context for this operation
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "data3", authorities = "path")
	public void getData3(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();
		System.out.println(routingContext.request().params());
		System.out.println(((JsonObject) routingContext.data().get("auth")));
		new JsonObject(routingContext.data().get("auth").toString());

		HttpUtil.endResponse(response, HttpResponseStatus.OK, new JsonObject().put("data", "secret data"));

		// HttpUtil.endResponse(response, HttpResponseStatus.OK, "secret data");
	}
	
	/**
	 * Returns the status bad request.
	 *
	 * @param routingContext routing context for this operation
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "badReq", authorities = "*")
	public void getStatusBadRequest(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();

		HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST, new JsonObject().put("data", "secret data"));

	}

	/**
	 * Returns the data2.
	 *
	 * @param routingContext routing context for this operation
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "get")
	public void getData2(HttpRoutingContext routingContext) {
		try {
			HttpServerResponse response = routingContext.response();

			// System.out.println(1);
		//	System.out.println(routingContext.request().headers());

			// System.out.println(routingContext.request().getParam("searchText"));
			/*
			 * HttpUtil.endResponse(response, HttpResponseStatus.OK,
			 * "This is WiLabs Example RestAPI method \r\nParams : \r\n  " +
			 * routingContext.request().params() + "\r\nHeaders : \r\n  " +
			 * routingContext.request().headers() + "\r\n Body: \r\n  " +
			 * routingContext.getBody());
			 */
			System.out.println(routingContext.request().getFormData());

			application().eventBus().request("GatewayByConfigApp", "dd", h -> {
				//System.out.println(h.repliedNode());
				HttpUtil.endResponse(response, HttpResponseStatus.OK, "ok");
			});

			// HttpUtil.endResponse(response, HttpResponseStatus.OK, new
			// JsonObject().put("test", "test"));
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Handles the supplied routing context for this test controller.
	 *
	 * @param routingContext routing context for this operation
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "runClient")
	public void runClient(HttpRoutingContext routingContext) {
		try {
			HttpServerResponse response = routingContext.response();

			testMulti(application());

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	private static void testMulti(AppRookApplication result) {

		sendGet(result, h -> {
			try {
				Thread.sleep(200);
				testMulti(result);
			} catch (InterruptedException e) {
				// TODO Auto-generated catch block
				e.printStackTrace();
			}

		});

	}

	private static void sendGet(AppRookApplication result, Handler<AsyncResult<Void>> handler) {
		try {
			HttpClientConfig config = new HttpClientConfig();
			config.setSsl(true);

			HttpClient client = new HttpClient(result, config);

			client.onConnectionClosed(cc -> {
				System.out.println("Connection closed");

			});

			client.onExceptionCaught(he -> {
				System.out.println(he.getMessage());
			});

			HttpClientRequest request2 = client.get(43301, "127.0.0.1", "/api/test1/test/get");

			String exampleToken = System.getenv("APPROOK_EXAMPLE_HTTP_TOKEN");
			if (exampleToken == null) {
				exampleToken = java.util.Objects.requireNonNull(System.getenv("WILABS_API_KEY"),
						"Set APPROOK_EXAMPLE_HTTP_TOKEN for the example HTTP endpoint");
			}
			request2.headers().add("API_KEY", exampleToken);

			request2.go().onComplete(c -> {

				if (c.result().status() == HttpResponseStatus.OK) {
					c.result().bodyHandler(new DefaultHttpResponseBodyHandler() {
						@Override
						public void handle(Buffer event) {
							System.out.println("rq");
							client.close();
							handler.handle(Future.succeededFuture());

						}
					});
				} else {
					System.out.println(c.result());
				}

			});
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Handles the supplied routing context for this test controller.
	 *
	 * @param routingContext routing context for this operation
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "getUser")
	public void get2(HttpRoutingContext routingContext) {
		HttpServerResponse response = routingContext.response();
		System.out.println(routingContext.request().params());
		HttpUtil.endResponse(response, HttpResponseStatus.OK,
				"This is WiLabs Example RestAPI method \r\nParams : \r\n  " + routingContext.request().params()
						+ "\r\nHeaders : \r\n  " + redactedHeaders(routingContext.request().headers()) + "\r\n Body: \r\n  "
						+ routingContext.getBody());
	}

	static HttpHeaders redactedHeaders(HttpHeaders headers) {
		HttpHeaders redacted = DefaultHttpHeadersFactory.headersFactory().newHeaders();
		for (var header : headers) {
			redacted.add(header.getKey(), "[redacted]");
		}
		return redacted;
	}

	/**
	 * Handles the supplied routing context for this test controller.
	 *
	 * @param routingContext routing context for this operation
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "post")
	public void post(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();

		System.out.println("params -> " + routingContext.params());
		System.out.println("form data -> " + routingContext.request().getFormData());
		System.out.println("body -> " + routingContext.request().getBody());
		System.out.println(routingContext.getUploadedFiles());

		HttpUtil.endResponse(response, HttpResponseStatus.OK, new JsonObject().put("response", "test"));
	}

	/**
	 * Sends the message file through the configured transport.
	 *
	 * @param routingContext routing context for this operation
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "sendFile")
	public void sendFile(HttpRoutingContext routingContext) {
		try {
			HttpServerResponse response = routingContext.response();

			System.out.println(routingContext.getUploadedFiles());
			System.out.println(routingContext.request().getFormData());
			HttpUtil.endResponse(response, HttpResponseStatus.OK, "secret data :" + routingContext.getUploadedFiles());
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

}
