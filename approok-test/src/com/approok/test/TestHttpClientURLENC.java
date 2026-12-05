package com.approok.test;

import java.net.URI;

import com.approok.app.ApplicationBuilder;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.security.AccessEntry;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.HttpHeaderValues;
import com.approok.web.http.HttpResponseBodyHandler;
import com.approok.web.http.client.HttpClient;
import com.approok.web.http.client.HttpClientRequest;

/** Sends a URL-encoded form to a caller-supplied demo HTTPS endpoint. */
public class TestHttpClientURLENC {

	/** Creates the form example. */
	public TestHttpClientURLENC() {
	}

	/** Runs the example with an HTTPS endpoint supplied by the operator. */
	public static void main(String[] args) {
		if (args.length != 1) {
			throw new IllegalArgumentException("Usage: TestHttpClientURLENC <https-url>");
		}
		URI endpoint = DemoEnvironment.httpsEndpoint(args[0]);
		HttpClientConfig config = DemoEnvironment.httpsClientConfig();
		EventBusConfig eventBusConfig = new EventBusConfig().withAccessEntry(AccessEntry.any());

		ApplicationBuilder.standart().setCluster(false).name("demo-form-client")
				.setEventBusConfig(eventBusConfig).setClusterConfig(null)
				.build(EventBusApplication.class, built -> {
					if (built.failed()) {
						built.cause().printStackTrace();
						return;
					}
					EventBusApplication application = built.result();
					application.deploy(deployed -> {
						if (deployed.failed()) {
							deployed.cause().printStackTrace();
							return;
						}
						sendForm(application, config, endpoint);
					});
				});
	}

	private static void sendForm(AppRookApplication application, HttpClientConfig config, URI endpoint) {
		HttpClient client = new HttpClient(application, config);
		int port = endpoint.getPort() == -1 ? 443 : endpoint.getPort();
		HttpClientRequest request = client.post(port, endpoint.getHost(), DemoEnvironment.requestTarget(endpoint));
		DemoEnvironment.preserveRawQuery(request);
		request.setContentType(HttpHeaderValues.APPLICATION_X_WWW_FORM_URLENCODED);
		request.addBodyAttributes("label", "AppRook example");
		request.addBodyAttributes("message", "first + second & third");
		request.go().onComplete(result -> {
			if (result.failed()) {
				System.err.println("Form request failed (" + result.cause().getClass().getSimpleName() + ")");
				client.close();
				application.stopApplication(stopped -> {});
				return;
			}
			System.out.println("Form response: HTTP " + result.result().status().code());
			result.result().bodyHandler(new HttpResponseBodyHandler() {
				@Override
				public void handleRequestBody(Buffer body) {
				}

				@Override
				public void handleEnd() {
					client.close();
					application.stopApplication(stopped -> {});
				}
			});
		});
	}
}
