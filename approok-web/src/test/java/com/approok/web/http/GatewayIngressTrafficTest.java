package com.approok.web.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.json.Json;
import com.approok.core.log.Logger;
import com.approok.core.socket.AbstractServer;
import com.approok.core.telemetry.GatewayUniqueIpConfig;
import com.approok.core.telemetry.TelemetryConfig;
import com.approok.core.telemetry.TelemetryConfig.LiveTraffic;
import com.approok.core.traffic.GatewayIngress;
import com.approok.core.traffic.TrafficDiagnostics.CountryData;
import com.approok.core.traffic.TrafficDiagnostics.CountryGroup;
import com.approok.web.app.GatewayApplication;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpServerConfig;

import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderResult;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.NetUtil;

class GatewayIngressTrafficTest {
	@TempDir Path directory;

	@Test
	void listenerWaitsForCountryAndKeyPreparationWithoutBlockingTheContext() throws Exception {
		var country = Files.writeString(directory.resolve("gateway-countries.csv"), "203.0.113.9,203.0.113.9,TR\n");
		// Fixed fixture bytes are for this test's local key only.
		var key = Files.write(directory.resolve("gateway.key"), new byte[32]);
		var app = gateway(country, key);
		var server = proxyServer(app);
		var releaseWorker = new CompletableFuture<Void>();
		var contextResponsive = new CompletableFuture<Void>();
		var bound = new CompletableFuture<AsyncResult<AbstractServer<HttpMessageSocket<HttpRequest>>>>();
		try {
			app.runOnWorker(ignored -> releaseWorker.join());
			app.runOnContext(ignored -> {
				server.listen(bound::complete);
				contextResponsive.complete(null);
			});
			contextResponsive.get(5, TimeUnit.SECONDS);
			assertFalse(bound.isDone());
			assertNull(app.trafficDiagnostics().sample(app.id()).gatewayIngress());
			releaseWorker.complete(null);
			var result = bound.get(5, TimeUnit.SECONDS);
			assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
			assertEquals("listening", app.httpServerDiagnostics().sample(app.id(), null).listeners().getFirst().state());
			assertEquals(CountryData.AVAILABLE, app.trafficDiagnostics().sample(app.id()).gatewayIngress().countryData());
		} finally {
			releaseWorker.complete(null);
			stop(app, server);
		}
	}

	@Test
	void missingRequiredGatewayKeyReportsAListenFailureBeforeBind() throws Exception {
		var app = gateway(null, directory.resolve("missing.key"));
		var server = proxyServer(app);
		try {
			var bound = new CompletableFuture<AsyncResult<AbstractServer<HttpMessageSocket<HttpRequest>>>>();
			app.runOnContext(ignored -> server.listen(bound::complete));
			var failure = bound.get(5, TimeUnit.SECONDS).cause();
			assertInstanceOf(IllegalStateException.class, failure);
			assertTrue(failure.getMessage().contains("32 random bytes"));
			var observation = app.httpServerDiagnostics().sample(app.id(), null).listeners().getFirst();
			assertEquals("failed", observation.state());
			assertNull(observation.boundAddress());
			assertNull(server.getProxyClient());
		} finally {
			stop(app, server);
		}
	}

	private static GatewayApplication gateway(Path country, Path key) {
		var runtime = AppRookConfig.defaultConfig();
		runtime.setContextThreadCount(1);
		runtime.setWorkerThreadCount(1);
		var ipHistory = new GatewayUniqueIpConfig(true, false, "UTC", 8, 1, 1, 256, 65536, 1000,
				key.toString(), null, null);
		runtime.setTelemetryConfig(new TelemetryConfig(1, null, null, null, null, null, ipHistory));
		var gateway = new GatewayApplication("gateway-test", runtime);
		gateway.logger(Logger.create());
		var configuration = GatewayConfig.getDefault();
		if (country != null) configuration.setTrafficCountryFile(country.toString());
		gateway.setGatewayConfig(configuration);
		return gateway;
	}

	private static HttpProxyServer proxyServer(GatewayApplication app) {
		var config = new HttpServerConfig().setHost("127.0.0.1").setPort(0).setRootPath("/api");
		config.setWorkerThreads(1);
		return new HttpProxyServer(app, config);
	}

	private static void stop(GatewayApplication app, HttpProxyServer server) throws InterruptedException {
		server.stop();
		server.getWorkerGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
		app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
		app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
	}

	@Test
	void decodedGatewayFailuresCountSocketPeersUsingTheLocalCountryFile() throws Exception {
		String usa = "198.51.100.7";
		String turkey = "203.0.113.9";
		String unknown = "192.0.2.12";
		var selected = Files.writeString(directory.resolve("countries.csv"), """
				ip_start,ip_end,country
				198.51.100.0,198.51.100.255,US
				203.0.113.0,203.0.113.255,TR
				""");
		var legacy = Files.writeString(directory.resolve("legacy.csv"), usa + "," + usa + ",DE\n");
		try (var fixture = new ProxyTestSupport(new HttpClientConfig())) {
			fixture.context.getAppRookConfig().setTelemetryConfig(new TelemetryConfig(1, null, null,
					new LiveTraffic(120, 10, 3, 8, selected.toString())));
			var ingress = fixture.server.configureIngress(legacy.toString());
			fixture.server.requestHandler((request, channel, handler) -> handler.handle(Future.failedFuture(
					new HttpProxyRoutingException(request.uri().equals("/unavailable")
							? HttpResponseStatus.SERVICE_UNAVAILABLE : HttpResponseStatus.NOT_FOUND))));

			assertEquals(404, send(fixture, ingress, usa, 40100, "/missing", turkey));
			assertEquals(503, send(fixture, ingress, usa, 40101, "/unavailable", unknown));
			assertEquals(404, send(fixture, ingress, turkey, 40102, "/missing", usa));
			var before = fixture.context.trafficDiagnostics().sample("gateway");
			assertEquals(120, before.windowSeconds());
			assertEquals(10, before.bucketSeconds());
			assertEquals(Set.of(new CountryGroup("US", 1, 2), new CountryGroup("TR", 1, 1)),
					Set.copyOf(before.gatewayIngress().groups()));

			assertEquals(404, send(fixture, ingress, unknown, 40103, "/missing", usa));
			assertEquals(503, send(fixture, ingress, "127.0.0.1", 40104, "/unavailable", turkey));
			try (var invalid = channel(fixture, ingress, "192.0.2.200", 40105, false)) {
				var request = new HttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/api/missing", true);
				request.setDecoderResult(DecoderResult.failure(new IllegalArgumentException("invalid request")));
				invalid.channel().writeInbound(request);
				assertEquals(400, status(invalid.channel()));
			}
			var sample = fixture.context.trafficDiagnostics().sample("gateway");
			var report = sample.gatewayIngress();
			assertTrue(report.truncated());
			assertEquals(CountryData.AVAILABLE, report.countryData());
			assertEquals(Set.of(new CountryGroup("US", 0, 2), new CountryGroup("TR", 1, 1),
					new CountryGroup("UNKNOWN", 1, 1), new CountryGroup("PRIVATE", 1, 1)), Set.copyOf(report.groups()));
			String wire = Json.encode(sample);
			for (String value : new String[]{usa, turkey, unknown, "127.0.0.1", "addressKey", "digest"}) {
				assertFalse(wire.contains(value));
			}
		}
	}

	@Test
	void optionalCountryDataPreservesLegacyConfiguredFileAndPrivateUnknownGroups() throws Exception {
		String peer = "203.0.113.9";
		var legacy = Files.writeString(directory.resolve("legacy.csv"), peer + "," + peer + ",TR\n");
		try (var fixture = new ProxyTestSupport(new HttpClientConfig())) {
			var ingress = fixture.server.configureIngress(legacy.toString());
			ingress.record(NetUtil.createInetAddressFromIpAddressString(peer));
			assertEquals(new CountryGroup("TR", 1, 1), fixture.context.trafficDiagnostics()
					.sample("gateway").gatewayIngress().groups().getFirst());
		}
		for (var mode : Set.of(CountryData.NOT_CONFIGURED, CountryData.UNAVAILABLE)) {
			try (var fixture = new ProxyTestSupport(new HttpClientConfig())) {
				var ingress = fixture.server.configureIngress(mode == CountryData.NOT_CONFIGURED
						? null : directory.resolve("missing.csv").toString());
				ingress.record(NetUtil.createInetAddressFromIpAddressString(peer));
				ingress.record(NetUtil.createInetAddressFromIpAddressString("127.0.0.1"));
				var report = fixture.context.trafficDiagnostics().sample("gateway").gatewayIngress();
				assertEquals(mode, report.countryData());
				assertEquals(Set.of(new CountryGroup("PRIVATE", 1, 1), new CountryGroup("UNKNOWN", 1, 1)),
						Set.copyOf(report.groups()));
			}
		}
	}

	private static int send(ProxyTestSupport fixture, GatewayIngress ingress, String peer, int port,
			String path, String forwarded) throws Exception {
		try (var fixtureChannel = channel(fixture, ingress, peer, port, true)) {
			var socket = fixtureChannel.channel();
			String request = "GET /api" + path + " HTTP/1.1\r\nHost: localhost\r\nX-Forwarded-For: "
					+ forwarded + "\r\nForwarded: for=" + forwarded + "\r\n\r\n";
			socket.writeInbound(Unpooled.copiedBuffer(request, StandardCharsets.US_ASCII));
			return status(socket);
		}
	}

	private static int status(EmbeddedChannel channel) {
		FullHttpResponse response = channel.readOutbound();
		try {
			return response.status().code();
		} finally {
			response.release();
		}
	}

	private static FixtureChannel channel(ProxyTestSupport fixture, GatewayIngress ingress, String peer, int port, boolean decode)
			throws Exception {
		var address = new InetSocketAddress(NetUtil.createInetAddressFromIpAddressString(peer), port);
		var channel = new EmbeddedChannel(false, false) {
			@Override protected SocketAddress remoteAddress0() { return address; }
		};
			if (decode) channel.pipeline().addLast(new AppRookHttpRequestDecoder(fixture.serverConfig));
		channel.pipeline().addLast(HttpProxyServerChannelInitializer.ingressHandler(ingress), fixture.adapter());
		channel.register();
		return new FixtureChannel(channel);
	}

	private record FixtureChannel(EmbeddedChannel channel) implements AutoCloseable {
		@Override public void close() { channel.finishAndReleaseAll(); }
	}
}
