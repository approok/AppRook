package com.approok.test;

import java.net.URI;

import com.approok.app.ApplicationBuilder;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.tcp.ProxyConfig;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.HttpResponseBodyHandler;
import com.approok.web.http.client.HttpClient;
import com.approok.web.http.client.HttpClientRequest;

/** Sends an HTTPS request through an operator-selected proxy. */
public class TestProxyApp {

	/** Creates the proxy example. */
	public TestProxyApp() {
	}

	/** Runs the example using the supplied proxy and HTTPS endpoint. */
	public static void main(String[] args) {
		if (args.length != 3) {
			throw new IllegalArgumentException("Usage: TestProxyApp <proxy-host> <proxy-port> <https-url>");
		}
		URI endpoint = DemoEnvironment.httpsEndpoint(args[2]);
		ProxyConfig proxy = new ProxyConfig();
		proxy.setHost(args[0]);
		proxy.setPort(Integer.parseInt(args[1]));
		HttpClientConfig config = DemoEnvironment.httpsClientConfig();
		config.setProxyConfig(proxy);
		EventBusConfig eventBusConfig = new EventBusConfig().withAccessEntry(AccessEntry.any());

		ApplicationBuilder.standart().setCluster(false).name("demo-proxy-client")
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
						request(application, config, endpoint);
					});
				});
	}

	private static void request(AppRookApplication application, HttpClientConfig config, URI endpoint) {
		HttpClient client = new HttpClient(application, config);
		int port = endpoint.getPort() == -1 ? 443 : endpoint.getPort();
		HttpClientRequest request = client.get(port, endpoint.getHost(), DemoEnvironment.requestTarget(endpoint));
		DemoEnvironment.preserveRawQuery(request);
		request.go().onComplete(result -> {
			if (result.failed()) {
				System.err.println("Proxy request failed (" + result.cause().getClass().getSimpleName() + ")");
				client.close();
				application.stopApplication(stopped -> {});
				return;
			}
			System.out.println("Proxy response: HTTP " + result.result().status().code());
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
