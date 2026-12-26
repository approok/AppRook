package com.approok.management;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheDiagnostics;
import com.approok.cache.CacheGroup;
import com.approok.cache.QueueCache;
import com.approok.cache.QueueCacheConfig;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.NodeHealth;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.eventbus.ConsumerDiagnostics;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Logger;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.http.HttpServerDiagnostics;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TCPServer;
import com.approok.core.socket.tcp.TCPServerConfig;
import com.approok.core.socket.tcp.TCPServerDiagnostics;
import com.approok.core.telemetry.ResourceHistoryConfig;
import com.approok.core.telemetry.TelemetryConfig;
import com.approok.core.telemetry.TelemetryConfig.LiveTraffic;
import com.approok.core.traffic.TrafficDiagnostics;
import com.approok.core.traffic.TrafficDiagnostics.CountryData;
import com.approok.core.type.CacheMode;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.QueueCapacityMode;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.worker.AbstractQueueEntry;
import com.approok.core.worker.QueueDiagnostics;
import com.approok.core.worker.QueueEntryImpl;
import com.approok.core.worker.QueueWorker;
import com.approok.security.type.SecureObjectType;
import com.approok.web.HttpUtil;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpServer;
import com.approok.web.http.route.HttpRouter;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.ssl.ClientAuth;
import io.netty.util.NetUtil;

class ManagementLocalAdminTest {
	private static final String USER_NAME = "operator";
	private static final String PASSWORD = "test-şifre:with:colons";
	private static final String STORE_PASSWORD = "fixture-keystore";
	private static final String SHARED_TOPIC = "fixture:events + shared";
	private static final String PEER_ONLY_TOPIC = "fixture:events:peer-only";

	@TempDir Path temporary;

	@Test
	void mqttInspectionRecoversFromRejectedSubmissionAndRejectsOverlappingRequests() throws Exception {
		Path userFile = temporary.resolve("user.wli");
		ManagementUserRepository.createUserFile(userFile, USER_NAME, PASSWORD.toCharArray());
		Path store = createKeyStore();
		var nextInspection = new AtomicReference<Consumer<Handler<Void>>>();
		ManagementApplication app = application(userFile, runtime -> new ManagementApplication("wilabs-management", runtime) {
			@Override public void runOnWorker(Handler<Void> action) {
				if (nextInspection.get() != null && StackWalker.getInstance().walk(frames -> frames.anyMatch(
						frame -> frame.getClassName().equals(ControllerMqtt.class.getName())))) {
					var intercept = nextInspection.getAndSet(null);
					if (intercept != null) {
						intercept.accept(action);
						return;
					}
				}
				super.runOnWorker(action);
			}
		});
		configureTls(app, store);
		try (HttpClient https = HttpClient.newBuilder().sslContext(trust(store)).connectTimeout(Duration.ofSeconds(5)).build()) {
			var started = start(app);
			assertTrue(started.succeeded(), () -> String.valueOf(started.cause()));
			int port = app.getEndPointConfig().getPort();
			String auth = basic(USER_NAME, PASSWORD);
			String path = "mqtt/brokers";
			nextInspection.set(action -> { throw new RejectedExecutionException("test worker rejection"); });
			var rejected = get(https, port, path, auth);
			var recovered = get(https, port, path, auth);
			assertAll(() -> assertMqttInspectionUnavailable(rejected),
					() -> assertEquals(0, json(recovered, 200).getJsonArray("brokers").size()));

			var queued = new CompletableFuture<Handler<Void>>();
			nextInspection.set(queued::complete);
			var request = HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + port + "/mgt/" + path))
					.timeout(Duration.ofSeconds(15)).header("Authorization", auth).build();
			var active = https.sendAsync(request, HttpResponse.BodyHandlers.ofString());
			var work = queued.get(5, TimeUnit.SECONDS);
			try {
				assertMqttInspectionUnavailable(get(https, port, path, auth));
				assertMqttInspectionUnavailable(get(https, port, path, auth));
				assertFalse(active.isDone());
			} finally {
				app.runOnWorker(work);
			}
			assertEquals(0, json(active.get(5, TimeUnit.SECONDS), 200).getJsonArray("brokers").size());
			assertEquals(200, get(https, port, path, auth).statusCode());
		} finally {
			stop(app);
		}
	}

	private static void assertMqttInspectionUnavailable(HttpResponse<String> response) {
		assertEquals("mqtt_observation_unavailable", json(response, 503).getString("error"));
		assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
	}

	@Test
	void firstRunFilesArePreparedOnTheWorkerBeforeBinding() throws Exception {
		Path userFile = temporary.resolve("management/user.wli");
		ManagementApplication app = application(userFile);
		configureTls(app, createKeyStore());
		var releaseWorker = new CompletableFuture<Void>();
		var contextResponsive = new CompletableFuture<Void>();
		var deployed = new CompletableFuture<AsyncResult<AppRookApplication>>();
		try {
			app.runOnWorker(ignored -> releaseWorker.join());
			app.runOnContext(ignored -> {
				app.initEndPoint(deployed::complete);
				contextResponsive.complete(null);
			});
			contextResponsive.get(5, TimeUnit.SECONDS);
			assertFalse(deployed.isDone());
			assertFalse(Files.exists(setupCodeFile(userFile)));
			releaseWorker.complete(null);
			var result = deployed.get(10, TimeUnit.SECONDS);
			assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
			assertTrue(Files.isRegularFile(setupCodeFile(userFile)));
			assertTrue(app.webServer().isListening());
		} finally {
			releaseWorker.complete(null);
			stop(app);
		}
	}

	@Test
	void stoppingWhileAdministratorPreparationIsQueuedLeavesNoListener() throws Exception {
		var app = application(temporary.resolve("user.wli"));
		configureTls(app, createKeyStore());
		var releaseWorker = new CompletableFuture<Void>();
		var stopped = new CompletableFuture<AsyncResult<Void>>();
		var deployed = new CompletableFuture<AsyncResult<AppRookApplication>>();
		try {
			app.runOnWorker(ignored -> releaseWorker.join());
			app.runOnContext(ignored -> {
				app.initEndPoint(deployed::complete);
				app.stopApplication(stopped::complete);
			});
			assertTrue(stopped.get(5, TimeUnit.SECONDS).succeeded());
			releaseWorker.complete(null);
			assertTrue(deployed.get(5, TimeUnit.SECONDS).failed());
			assertNull(app.webServer());
		} finally {
			releaseWorker.complete(null);
			stop(app);
		}
	}

	@Test
	void rejectedTelemetryHealthScheduleClosesTheBoundEndpointAndStartedHistory() throws Exception {
		int healthPollMs = 9_100;
		var timers = ConcurrentHashMap.<Long>newKeySet();
		var closedTimers = ConcurrentHashMap.<Long>newKeySet();
		var portAtRejection = new CompletableFuture<Integer>();
		var failure = new RejectedExecutionException("telemetry health schedule rejected");
		ManagementApplication app = application(temporary.resolve("user.wli"), runtime ->
				new ManagementApplication("wilabs-management", runtime) {
					@Override public long periodic(Handler<Void> action, long delay, long period) {
						if (delay == 100 && period == healthPollMs) {
							portAtRejection.complete(webServer().isListening() ? getEndPointConfig().getPort() : -1);
							throw failure;
						}
						long timer = super.periodic(action, delay, period);
						if (delay == 100) timers.add(timer);
						return timer;
					}

					@Override public void cancel(long timer) {
						super.cancel(timer);
						if (timers.contains(timer)) closedTimers.add(timer);
					}
				});
		var resources = new ResourceHistoryConfig(true, temporary.resolve("history").toString(),
				4_300, ResourceHistoryConfig.DEFAULT_PENDING, ResourceHistoryConfig.DEFAULT_DISK_BYTES,
				ResourceHistoryConfig.DEFAULT_SERIES, ResourceHistoryConfig.DEFAULT_QUERY_BUCKETS, ResourceHistoryConfig.DEFAULT_TIERS);
		app.getAppRookConfig().setTelemetryConfig(new TelemetryConfig(1, null, null, null, null, null, null,
				new TelemetryConfig.Health(healthPollMs, 20_000, 16), resources));
		configureTls(app, createKeyStore());

		try {
			var callbacks = new LinkedBlockingQueue<AsyncResult<AppRookApplication>>();
			app.<AppRookApplication>deploy(callbacks::add);
			var result = callbacks.poll(10, TimeUnit.SECONDS);
			assertNotNull(result, "deployment must complete with the startup failure");
			assertSame(failure, result.cause());
			assertEquals(0, failure.getSuppressed().length);
			int port = portAtRejection.get(5, TimeUnit.SECONDS);
			assertTrue(port > 0, "the HTTPS listener was bound when scheduling failed");
			assertFalse(app.webServer().isListening());
			try (var replacement = new ServerSocket()) {
				replacement.bind(new InetSocketAddress("127.0.0.1", port));
			}
			assertEquals(2, timers.size(), "resource and workload history both started");
			assertEquals(timers, closedTimers);
			assertNull(callbacks.poll(250, TimeUnit.MILLISECONDS), "deployment callback must run once");
		} finally {
			stop(app);
		}
	}

	@Test
	void setupCreatesAnExclusivePbkdf2RecordWithAStableIdentity() throws Exception {
		Path userFile = temporary.resolve("management/user.wli");
		ManagementUserRepository.createUserFile(userFile, USER_NAME, PASSWORD.toCharArray());
		String original = Files.readString(userFile);
		JsonObject record = new JsonObject(original);
		assertFalse(original.contains(PASSWORD));
		assertNotNull(record.getLong("createdTime"));
		assertTrue(record.getString("passwordVerifier").startsWith("pbkdf2-sha256$v1$"));
		assertThrows(FileAlreadyExistsException.class,
				() -> ManagementUserRepository.createUserFile(userFile, "replacement", PASSWORD.toCharArray()));
		assertEquals(original, Files.readString(userFile));

		var admin = new ManagementUserRepository(null, userFile).getUsers().getFirst();
		var reloaded = new ManagementUserRepository(null, userFile).getUsers().getFirst();
		assertEquals(admin.getId(), reloaded.getId());
		assertEquals(USER_NAME, reloaded.getUserName());
		assertEquals(SecureObjectType.PBKDF2, reloaded.getPassword().getType());
		assertTrue(reloaded.getPassword().equals(PASSWORD));
		assertFalse(reloaded.getPassword().equals("incorrect"));
	}

	@Test
	void managementRequiresTlsAndRejectsAnInvalidAdministratorFile() throws Exception {
		Path userFile = temporary.resolve("user.wli");
		ManagementApplication app = application(userFile);
		try {
			assertTrue(start(app).cause().getMessage().contains("requires TLS"));
			assertFalse(Files.exists(setupCodeFile(userFile)));

			Path store = createKeyStore();
			configureTls(app, store);
			Files.writeString(userFile, "legacy metadata");
			assertTrue(start(app).cause().getMessage().contains("Run ManagementAdminSetup"));
			assertTrue(app.webServer() == null || !app.webServer().isListening());
			assertEquals("legacy metadata", Files.readString(userFile));
			assertFalse(Files.exists(setupCodeFile(userFile)));
		} finally {
			stop(app);
		}
	}

	@Test
	void browserSetupCreatesTheAdministratorOnceOverHttps() throws Exception {
		Path userFile = temporary.resolve("first-run").resolve("user.wli");
		Path setupCodeFile = setupCodeFile(userFile);
		Path store = createKeyStore();
		String authorization = basic(USER_NAME, PASSWORD);
		try (HttpClient https = HttpClient.newBuilder().sslContext(trust(store))
				.connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build()) {
			ManagementApplication app = application(userFile);
			configureTls(app, store);
			String provisioned;
			try {
				var started = start(app);
				assertTrue(started.succeeded(), () -> String.valueOf(started.cause()));
				int port = app.getEndPointConfig().getPort();
				String origin = "https://127.0.0.1:" + port;

				var entry = get(https, port, "ui/", null);
				assertEquals(303, entry.statusCode());
				assertEquals("setup/", entry.headers().firstValue("Location").orElseThrow());
				assertEquals(401, get(https, port, "cluster/overview", null).statusCode());
				assertEquals(401, get(https, port, "cluster/overview", authorization).statusCode());

				assertFalse(Files.exists(userFile));
				assertTrue(Files.isRegularFile(setupCodeFile));
				assertOwnerOnly(setupCodeFile);
				String code = Files.readString(setupCodeFile).strip();
				assertFalse(code.isBlank(), "Setup must write a nonempty local code");

				var setupPage = get(https, port, "ui/setup/", null);
				assertEquals(200, setupPage.statusCode());
				assertTrue(setupPage.sslSession().isPresent());
				assertTrue(setupPage.headers().firstValue("Content-Type").orElse("").startsWith("text/html"));
				assertEquals("same-origin", setupPage.headers().firstValue("Referrer-Policy").orElseThrow());
				assertFalse(setupPage.body().contains(code), "The public form must not disclose the code");
				assertTrue(setupPage.body().contains("Where to find the setup code"));
				assertTrue(setupPage.body().contains("management/user.wli.setup-code"));
				assertTrue(setupPage.body().contains("Management administrator setup code file"));
				for (String field : new String[]{"userName", "setupCode", "password", "confirmPassword"}) {
					assertTrue(setupPage.body().contains("name=\"" + field + "\""), "Missing setup field " + field);
				}

				String wrongCode = (code.startsWith("A") ? "B" : "A") + code.substring(1);
				var rejectedCode = submitSetup(https, port, origin, wrongCode, PASSWORD);
				assertEquals(403, rejectedCode.statusCode());
				assertEquals("same-origin", rejectedCode.headers().firstValue("Referrer-Policy").orElseThrow());
				assertEquals(403, submitSetup(https, port, null, code, PASSWORD).statusCode());
				assertEquals(403, submitSetup(https, port, "null", code, PASSWORD).statusCode());
				assertEquals(403, submitSetup(https, port, "http://127.0.0.1:" + port, code, PASSWORD).statusCode());
				assertEquals(403, submitSetup(https, port, "https://other.invalid", code, PASSWORD).statusCode());
				assertEquals(400, submitSetup(https, port, origin, code, PASSWORD + "x").statusCode());
				assertFalse(Files.exists(userFile));
				assertTrue(code.equals(Files.readString(setupCodeFile).strip()), "Rejected requests must preserve the code");

				var created = submitSetup(https, port, origin, code, PASSWORD);
				assertEquals(303, created.statusCode());
				assertEquals("../", created.headers().firstValue("Location").orElseThrow());
				assertFalse(Files.exists(setupCodeFile));
				provisioned = Files.readString(userFile);
				assertFalse(provisioned.contains(PASSWORD), "The administrator file must never store the password");
				assertFalse(provisioned.contains(code), "The administrator file must never store the setup code");
				var admin = new JsonObject(provisioned);
				assertEquals(USER_NAME, admin.getString("userName"));
				assertTrue(admin.getString("passwordVerifier").startsWith("pbkdf2-sha256$v1$"));

				assertEquals(409, submitSetup(https, port, origin, code, PASSWORD).statusCode());
				assertEquals(provisioned, Files.readString(userFile));
				assertEquals(401, get(https, port, "cluster/overview", null).statusCode());
				assertEquals(401, get(https, port, "cluster/overview", basic(USER_NAME, "incorrect")).statusCode());
				assertEquals(200, get(https, port, "cluster/overview", authorization).statusCode());
			} finally {
				stop(app);
			}

			ManagementApplication restarted = application(userFile);
			configureTls(restarted, store);
			try {
				var started = start(restarted);
				assertTrue(started.succeeded(), () -> String.valueOf(started.cause()));
				int port = restarted.getEndPointConfig().getPort();
				assertFalse(Files.exists(setupCodeFile));
				assertEquals(provisioned, Files.readString(userFile));
				assertEquals(200, get(https, port, "cluster/overview", authorization).statusCode());
				var entry = get(https, port, "ui/", null);
				// The Management console and its login page are supplied by approok-app.
				boolean consoleBundled = ManagementUi.class.getResource("/com/approok/app/management-ui/index.html") != null;
				assertEquals(consoleBundled ? 200 : 403, entry.statusCode());
				assertTrue(entry.headers().firstValue("Location").isEmpty());
			} finally {
				stop(restarted);
			}
		}
	}

	@Test
	void protectedApiAcceptsLocalCredentialsOverHttpsAcrossRestarts() throws Exception {
		Path userFile = temporary.resolve("user.wli");
		ManagementUserRepository.createUserFile(userFile, USER_NAME, PASSWORD.toCharArray());
		Path store = createKeyStore();
		try (HttpClient https = HttpClient.newBuilder().sslContext(trust(store))
				.connectTimeout(Duration.ofSeconds(5)).build()) {
			for (int boot = 0; boot < 2; boot++) {
				ManagementApplication app = application(userFile);
				configureTls(app, store);
				try {
					AsyncResult<AppRookApplication> started = start(app);
					assertTrue(started.succeeded(), () -> String.valueOf(started.cause()));
					int port = app.getEndPointConfig().getPort();
					var unauthenticated = get(https, port, "cluster/overview", null);
					assertEquals(401, unauthenticated.statusCode());
					assertTrue(unauthenticated.headers().firstValue("WWW-Authenticate").orElse("").startsWith("Basic "));
					assertEquals(401, get(https, port, "nodes/list", "Bearer obsolete-management-token").statusCode());
					assertEquals(401, get(https, port, "nodes/healthCheck", null).statusCode());
					assertEquals(401, get(https, port, "nodes/health", null).statusCode());
					assertEquals(401, get(https, port, "cluster/overview", basic(USER_NAME, "incorrect")).statusCode());
					assertEquals(401, get(https, port, "cluster/overview", "Basic invalid-base64!").statusCode());
					var authorized = get(https, port, "cluster/overview", basic(USER_NAME, PASSWORD));
					assertEquals(200, authorized.statusCode(), authorized.body());
					assertTrue(authorized.sslSession().isPresent());
					JsonObject topology = json(get(https, port, "cluster/topology", basic(USER_NAME, PASSWORD)), 200);
					assertEquals("standalone", topology.getString("mode"));
					assertEquals(app.id(), topology.getString("localNodeId"));
					assertEquals(1, topology.getJsonArray("nodes").size());
					assertEquals(0, topology.getJsonArray("links").size());
					assertEquals(401, get(https, port, "stream/transfers", null).statusCode());
					var stream = get(https, port, "stream/transfers", basic(USER_NAME, PASSWORD));
					var sample = json(stream, 200);
					assertEquals("no-store", stream.headers().firstValue("Cache-Control").orElseThrow());
					assertTrue(sample.getLong("observedAt") > 0);
					assertTrue(sample.getInteger("refreshIntervalMs") > 0);
					assertEquals(0L, sample.getLong("startedLinks"));
					assertEquals(0, sample.getJsonArray("recent").size());
					assertEquals(401, get(https, port, "traffic/snapshot", null).statusCode());
					var traffic = json(get(https, port, "traffic/snapshot", basic(USER_NAME, PASSWORD)), 200);
					assertEquals(300, traffic.getInteger("windowSeconds"));
					assertFalse(traffic.getBoolean("partial"));
					assertEquals(1, traffic.getJsonArray("nodes").size());
					assertEquals(0, traffic.getJsonArray("links").size());
					assertEquals(0, traffic.getJsonArray("gatewayIngress").size());
					Cache<Object> standalone = createCache(app, new CacheConfig<>("standalone"));
					awaitWrite(standalone, "standalone key");
					JsonObject local = json(get(https, port, cachePath("LOCAL:" + app.id() + ":standalone"),
							basic(USER_NAME, PASSWORD)), 200).getJsonObject("cache");
					assertEquals("node", local.getString("scope"));
					assertEquals("not_applicable", local.getJsonObject("replication").getString("state"));
					assertEquals(1L, node(local, app.id()).getLong("entryCount"));
				} finally {
					stop(app);
				}
			}
		}
	}

	@Test
	void queuesReportConfiguredCapacityAndLiveWorkerCountersWithoutMetricPublication() throws Exception {
		Path userFile = temporary.resolve("user.wli");
		ManagementUserRepository.createUserFile(userFile, USER_NAME, PASSWORD.toCharArray());
		Path store = createKeyStore();
		ManagementApplication app = application(userFile);
		configureTls(app, store);
		try (HttpClient https = HttpClient.newBuilder().sslContext(trust(store))
				.connectTimeout(Duration.ofSeconds(5)).build()) {
			var started = start(app);
			assertTrue(started.succeeded(), () -> String.valueOf(started.cause()));
			int port = app.getEndPointConfig().getPort();
			String auth = basic(USER_NAME, PASSWORD);
			var bounded = createQueue(app, new QueueCacheConfig<Object>("bounded queue:fixture", QueueCapacityMode.HOLD_EXISTING, 2)
					.setCacheMode(CacheMode.LOCAL));
			enqueue(bounded, "private queue entry");
			enqueue(bounded, "second private queue entry");
			createQueue(app, new QueueCacheConfig<Object>("unbounded", QueueCapacityMode.HOLD_EXISTING, -1)
					.setCacheMode(CacheMode.LOCAL));
			QueueWorker<QueueEntryImpl> worker = buildWorker(app,
					new CacheConfig<QueueEntryImpl>("worker backing").setCacheMode(CacheMode.LOCAL));
			try {
				var held = new CompletableFuture<Void>();
				worker.setOnExecute(execution -> {
					switch ((String) execution.getQueueEntry().getVal()) {
						case "finish" -> execution.finish();
						case "release" -> execution.release();
						case "fail" -> execution.fail();
						case "hold" -> held.complete(null);
						default -> held.completeExceptionally(new IllegalStateException("Unexpected extra running job"));
					}
				});
				for (String job : new String[]{"finish", "release", "fail", "hold", "waiting"}) {
					worker.addQueueEntry(AbstractQueueEntry.create(job));
				}
				worker.exucute();
				held.get(5, TimeUnit.SECONDS);

				assertEquals(401, get(https, port, "queues/list", null).statusCode());
				var list = json(get(https, port, "queues/list", auth), 200);
				assertFalse(list.getBoolean("partial"));
				var finite = queue(list, "bounded queue:fixture");
				assertEquals("QueueCache", finite.getString("kind"));
				assertEquals(2L, finite.getLong("capacity"));
				assertEquals(2L, finite.getLong("depth"));
				assertEquals(2L, finite.getLong("waiting"));
				assertEquals("HOLD_EXISTING", finite.getString("overflowPolicy"));
				assertNull(finite.getValue("running"));
				assertNull(finite.getValue("completed"));
				assertNull(finite.getValue("failed"));
				var details = json(get(https, port, queuePath(finite.getString("id")), auth), 200).getJsonObject("queue");
				assertEquals(2L, node(details, app.id()).getLong("depth"));
				assertNull(queue(list, "unbounded").getValue("capacity"));
				assertEquals(0L, queue(list, "unbounded").getLong("depth"));
				assertFalse(list.encode().contains("private queue entry"));

				var running = queue(list, "fixture-worker");
				String workerId = running.getString("id");
				assertEquals(401, get(https, port, queuePath(workerId), null).statusCode());
				var workerDetail = json(get(https, port, queuePath(workerId), auth), 200).getJsonObject("queue");
				assertEquals("QueueWorker", workerDetail.getString("kind"));
				assertEquals("worker backing", workerDetail.getString("backingCacheName"));
				assertEquals(app.id(), workerDetail.getString("depthSourceNodeId"));
				assertEquals(1, workerDetail.getInteger("parallelism"));
				assertNull(workerDetail.getValue("capacity"));
				assertEquals(2L, workerDetail.getLong("depth"));
				assertEquals(1L, workerDetail.getLong("waiting"));
				assertEquals(1L, workerDetail.getLong("running"));
				assertEquals(2L, workerDetail.getLong("completed"));
				assertEquals(1L, workerDetail.getLong("failed"));

				app.eventBus().consumer("fixture:maintenance-local", message -> message.replySuccess(new JsonObject()));
				String impactPath = "nodes/maintenance-impact?nodeId=" + app.id();
				assertEquals(401, get(https, port, impactPath, null).statusCode());
				assertEquals(400, get(https, port, "nodes/maintenance-impact", auth).statusCode());
				assertEquals(404, get(https, port, "nodes/maintenance-impact?nodeId=missing", auth).statusCode());
				var secondWorker = QueueWorker.create(app, "fixture-worker-shared", worker.getQueueCache(), 1, 30, 0, false);
				assertNotNull(secondWorker);
				HttpResponse<String> response;
				try {
					response = get(https, port, impactPath, auth);
				} finally {
					shutdown(secondWorker);
				}
				var impact = json(response, 200);
				assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
				assertEquals(app.id(), impact.getString("nodeId"));
				assertFalse(impact.getBoolean("partial"), impact::encode);
				var localTopic = impact.getJsonArray("consumers").streamAsJsonObject()
						.filter(row -> "fixture:maintenance-local".equals(row.getString("topic"))).findFirst().orElseThrow();
				assertEquals("local", localTopic.getString("scope"));
				assertEquals(1, localTopic.getInteger("selectedRegistrationCount"));
				assertEquals(0, localTopic.getJsonArray("activeAlternativeNodeIds").size());
				assertEquals(2L, queue(impact, "bounded queue:fixture").getLong("waiting"));
				var workerImpact = queue(impact, "fixture-worker");
				assertEquals(app.id(), workerImpact.getString("workerNodeId"));
				assertNotNull(workerImpact.getString("loadId"));
				var shared = queue(impact, "fixture-worker-shared");
				assertEquals(workerImpact.getString("loadId"), shared.getString("loadId"));
				var workers = List.of(workerImpact, shared);
				assertEquals(1, workers.stream().filter(row -> Long.valueOf(1).equals(row.getLong("waiting"))).count());
				assertEquals(1, workers.stream().filter(row -> Long.valueOf(1).equals(row.getLong("running"))).count());
				assertEquals(1, workers.stream().filter(row -> row.getLong("waiting") == null && row.getLong("running") == null).count());
				var backing = impact.getJsonArray("caches").streamAsJsonObject()
						.filter(row -> "worker backing".equals(row.getString("name"))).findFirst().orElseThrow();
				assertEquals("not_applicable", backing.getJsonObject("replication").getString("state"));
				assertTrue(backing.getJsonArray("roles").getList(String.class).contains("store"));
				assertFalse(impact.encode().contains("private queue entry"));

				String diagnosticTopic = ConsumerDiagnostics.topic(app.id());
				app.eventBus().removeConsumer(diagnosticTopic);
				long stale = impact.getLong("queriedAt") - 30_000;
				app.eventBus().consumer(diagnosticTopic, request -> request.replySuccess(new JsonObject()
						.put("nodeId", app.id()).put("observedAt", stale).put("applicationOnly", true)
						.put("bindings", List.of()).put("advertised", List.of())));
				var incomplete = json(get(https, port, impactPath, auth), 200);
				assertTrue(incomplete.getBoolean("partial"), incomplete::encode);
				var issue = incomplete.getJsonArray("issues").streamAsJsonObject()
						.filter(row -> "consumers".equals(row.getString("section"))).findFirst().orElseThrow();
				assertEquals("stale_observation", issue.getString("reason"));
				assertEquals(stale, issue.getLong("observedAt"));
				assertEquals(2L, queue(incomplete, "bounded queue:fixture").getLong("waiting"));

				shutdown(worker);
				assertEquals("queue_not_found", json(get(https, port, queuePath(workerId), auth), 404).getString("error"));
				assertEquals("invalid_queue_id", json(get(https, port, "queues/detail", auth), 400).getString("error"));
			} finally {
				shutdown(worker);
			}
		} finally {
			stop(app);
		}
	}

	@Test
	void maintenanceConsumerReportsSourceLimitsAndKeepsLegacyCatalog() throws Exception {
		Path userFile = temporary.resolve("user.wli");
		ManagementUserRepository.createUserFile(userFile, USER_NAME, PASSWORD.toCharArray());
		Path store = createKeyStore();
		ManagementApplication app = application(userFile);
		configureTls(app, store);
		try (HttpClient https = HttpClient.newBuilder().sslContext(trust(store)).connectTimeout(Duration.ofSeconds(5)).build()) {
			var started = start(app);
			assertTrue(started.succeeded(), () -> String.valueOf(started.cause()));
			int port = app.getEndPointConfig().getPort();
			String auth = basic(USER_NAME, PASSWORD);
			String path = "nodes/maintenance-impact?nodeId=" + app.id();
			String prefix = "fixture:maintenance-cap:";
			for (int i = 0; i < 257; i++) app.eventBus().consumer(prefix + i, request -> {});
			var limited = json(get(https, port, path, auth), 200);
			assertTrue(limited.getBoolean("partial"));
			assertTrue(limited.getJsonArray("consumers").size() > 0);
			assertTrue(limited.getJsonArray("issues").streamAsJsonObject().anyMatch(issue -> app.id().equals(issue.getString("nodeId"))
					&& "consumer_binding_limit".equals(issue.getString("reason")) && issue.getLong("observedAt", 0L) > 0));
			var legacy = json(get(https, port, "consumers/list", auth), 200);
			assertFalse(legacy.getBoolean("partial"), legacy::encode);
			assertEquals(257, legacy.getJsonArray("consumers").streamAsJsonObject()
					.filter(row -> row.getString("topic").startsWith(prefix)).count());
			for (int i = 0; i < 257; i++) app.eventBus().removeConsumer(prefix + i);

			String longTopic = prefix + "x".repeat(1800);
			for (int i = 0; i < 100; i++) app.eventBus().consumer(longTopic + i, request -> {});
			var oversized = json(get(https, port, path, auth), 200);
			assertTrue(oversized.getBoolean("partial"));
			assertEquals(0, oversized.getJsonArray("consumers").size());
			assertTrue(oversized.getJsonArray("issues").streamAsJsonObject().anyMatch(issue -> app.id().equals(issue.getString("nodeId"))
					&& "consumer_report_size_limit".equals(issue.getString("reason")) && issue.getLong("observedAt", 0L) > 0));
		} finally {
			stop(app);
		}
	}

	@Test
	void eventBusConsumerMeasuresLocalDeliveryFailuresAndReplies() throws Exception {
		Path userFile = temporary.resolve("user.wli");
		ManagementUserRepository.createUserFile(userFile, USER_NAME, PASSWORD.toCharArray());
		Path store = createKeyStore();
		ManagementApplication app = application(userFile);
		configureTls(app, store);
		try (HttpClient https = HttpClient.newBuilder().sslContext(trust(store))
				.connectTimeout(Duration.ofSeconds(5)).build()) {
			var started = start(app);
			assertTrue(started.succeeded(), () -> String.valueOf(started.cause()));
			int port = app.getEndPointConfig().getPort();
			String auth = basic(USER_NAME, PASSWORD);
			String topic = "fixture:évents + local";
			var registration = app.eventBus().consumer(topic, message -> {
				switch (body(message)) {
					case "async-fail" -> app.timer(ignored -> message.replyFail("fixture failure"), 30);
					case "fail-and-throw" -> {
						message.replyFail("fixture failure");
						throw new IllegalArgumentException("fixture throw after failure");
					}
					case "throw" -> throw new IllegalArgumentException("fixture handler throw");
					case "ok" -> message.replySuccess("fixture private response");
					default -> {}
				}
			});
			app.eventBus().consumer("fixture:idle", message -> {});
			app.eventBus().publish(topic, "one-way private message");
			var asyncFailure = new CompletableFuture<EventBusMessage>();
			app.eventBus().requestNoneQueue(topic, "async-fail", asyncFailure::complete);
			assertTrue(asyncFailure.get(5, TimeUnit.SECONDS).failed());
			assertThrows(IllegalArgumentException.class, () ->
					app.eventBus().requestNoneQueue(topic, "fail-and-throw", ignored -> {}));
			assertThrows(IllegalArgumentException.class, () -> app.eventBus().publish(topic, "throw"));
			var success = new CompletableFuture<EventBusMessage>();
			app.eventBus().requestNoneQueue(topic, "ok", success::complete);
			assertTrue(success.get(5, TimeUnit.SECONDS).succeeded());

			assertEquals(401, get(https, port, "consumers/list", null).statusCode());
			assertEquals(401, get(https, port, consumerPath(topic), null).statusCode());
			var listing = json(get(https, port, "consumers/list", auth), 200);
			assertEquals(5L, consumer(listing, topic).getJsonObject("metrics").getLong("receivedMessages"));
			var idle = consumer(listing, "fixture:idle").getJsonObject("metrics");
			assertEquals(0.0, idle.getDouble("messagesPerSecond"));
			assertNull(idle.getValue("avgProcessingMs"));
			var detail = json(get(https, port, consumerPath(topic), auth), 200).getJsonObject("consumer");
			assertEquals("active", detail.getString("status"));
			assertEquals(1, detail.getInteger("registrationCount"));
			var metrics = detail.getJsonObject("metrics");
			assertEquals(5L, metrics.getLong("receivedMessages"));
			assertEquals(5L, metrics.getLong("processedMessages"));
			assertEquals(3L, metrics.getLong("errorCount"));
			assertEquals(0L, metrics.getLong("inFlightHandlers"));
			assertEquals(5L, metrics.getLong("messagesInWindow"));
			assertEquals(60, metrics.getInteger("rateWindowSeconds"));
			assertEquals(5.0 / 60, metrics.getDouble("messagesPerSecond"), 1e-9);
			assertTrue(metrics.getDouble("avgProcessingMs") > 0);
			assertTrue(metrics.getDouble("maxProcessingMs") >= metrics.getDouble("avgProcessingMs"));
			assertEquals(3L, metrics.getLong("replyCount"));
			assertTrue(metrics.getDouble("avgReplyMs") > 0);
			var bound = node(detail, app.id()).getJsonArray("registrations").getJsonObject(0);
			assertEquals(registration.getId(), bound.getString("consumerId"));
			assertEquals(3L, bound.getJsonObject("metrics").getLong("errorCount"));
			assertFalse(detail.encode().contains("private"));

			app.eventBus().removeConsumer(topic);
			assertEquals("consumer_not_found",
					json(get(https, port, consumerPath(topic), auth), 404).getString("error"));
			assertEquals("topic_required", json(get(https, port, "consumers/detail", auth), 400).getString("error"));
		} finally {
			stop(app);
		}
	}

	@Test
	void tcpServerInventoryMeasuresPlainAndTlsListeners() throws Exception {
		Path userFile = temporary.resolve("user.wli");
		ManagementUserRepository.createUserFile(userFile, USER_NAME, PASSWORD.toCharArray());
		Path store = createKeyStore();
		ManagementApplication app = application(userFile);
		configureTls(app, store);
		SSLContext ssl = trust(store);
		TCPServer plain = null, tls = null, failed = null;
		try (HttpClient https = HttpClient.newBuilder().sslContext(ssl).connectTimeout(Duration.ofSeconds(5)).build()) {
			var started = start(app);
			assertTrue(started.succeeded(), () -> String.valueOf(started.cause()));
			int port = app.getEndPointConfig().getPort();
			String auth = basic(USER_NAME, PASSWORD);
			byte[] data = tcpFrame(101);
			byte[] failingData = tcpFrame(102);
			byte[] failedWrite = tcpFrame(103);
			byte[] reply = "tcp fixture reply".getBytes(StandardCharsets.UTF_8);
			plain = new TCPServer(app, tcpConfig(0));
			plain.onClientConnected(socket -> socket.handler(message -> {
				if (message.getCode() == 102) throw new IllegalStateException("fixture TCP message handler failure");
				if (message.getCode() == 103) {
					socket.writeAndFlush(new Object());
				} else {
					socket.writeAndFlush(Unpooled.wrappedBuffer(reply));
				}
			}));
			assertNull(listen(plain));

			assertEquals(401, get(https, port, "tcp-servers/list", null).statusCode());
			var listing = json(get(https, port, "tcp-servers/list", auth), 200);
			assertFalse(listing.getBoolean("partial"));
			var row = listing.getJsonArray("servers").getJsonObject(0);
			assertEquals(1, listing.getJsonArray("servers").size());
			assertEquals("application", row.getString("kind"));
			assertEquals("listening", row.getString("state"));
			assertEquals(app.id(), row.getString("nodeId"));
			assertFalse(row.getBoolean("tls"));
			assertEquals(0, row.getJsonObject("configuredAddress").getInteger("port"));
			assertEquals("127.0.0.1", row.getJsonObject("boundAddress").getString("host"));
			int boundPort = row.getJsonObject("boundAddress").getInteger("port");
			assertTrue(boundPort > 0);
			assertEquals(boundPort, row.getJsonObject("address").getInteger("port"));
			assertNotNull(row.getLong("startedAt"));
			assertNull(row.getLong("endedAt"));
			String id = row.getString("id");
			assertEquals(401, get(https, port, tcpServerPath(id), null).statusCode());
			assertEquals("invalid_tcp_server_id", json(get(https, port, "tcp-servers/detail", auth), 400).getString("error"));
			assertEquals("tcp_server_not_found",
					json(get(https, port, tcpServerPath(app.id() + ":" + UUID.randomUUID()), auth), 404).getString("error"));

			try (Socket first = new Socket("127.0.0.1", boundPort); Socket second = new Socket("127.0.0.1", boundPort)) {
				first.setSoTimeout(5000);
				first.getOutputStream().write(data);
				assertArrayEquals(reply, first.getInputStream().readNBytes(reply.length));
				second.getOutputStream().write(failingData);
				var sample = awaitTcpServer(https, port, auth, id, server ->
						server.getLong("activeConnections") == 2 && server.getLong("bytesWritten") == reply.length
								&& server.getLong("errorCount") == 1);
				assertEquals(id, sample.getString("id"));
				assertEquals(2L, sample.getLong("openedConnections"));
				assertEquals(0L, sample.getLong("closedConnections"));
				assertEquals((long) data.length + failingData.length, sample.getLong("bytesRead"));
				assertEquals(1L, sample.getJsonObject("errors").getLong("message"));
				assertEquals(60, sample.getInteger("rateWindowSeconds"));
				assertEquals(2L, sample.getLong("opensInWindow"));
				assertEquals(2.0 / 60, sample.getDouble("opensPerSecond"), 1e-9);
				first.getOutputStream().write(failedWrite);
				var withFailedWrite = awaitTcpServer(https, port, auth, id, server ->
						server.getJsonObject("errors").getLong("write") == 1);
				assertEquals(2L, withFailedWrite.getLong("errorCount"));
				assertEquals((long) reply.length, withFailedWrite.getLong("bytesWritten"));
			}
			var drained = awaitTcpServer(https, port, auth, id, server -> server.getLong("activeConnections") == 0);
			assertEquals(2L, drained.getLong("closedConnections"));
			assertEquals(2L, drained.getLong("closesInWindow"));
			assertEquals(2.0 / 60, drained.getDouble("closesPerSecond"), 1e-9);

			failed = new TCPServer(app, tcpConfig(boundPort));
			assertInstanceOf(java.net.BindException.class, listen(failed));
			var rejected = json(get(https, port, "tcp-servers/list", auth), 200).getJsonArray("servers").streamAsJsonObject()
					.filter(server -> "failed".equals(server.getString("state"))).findFirst().orElseThrow();
			assertEquals(1L, rejected.getJsonObject("errors").getLong("bind"));
			assertEquals(1L, rejected.getLong("errorCount"));
			assertNull(rejected.getJsonObject("boundAddress"));
			assertNotNull(rejected.getLong("endedAt"));
			plain.stop();
			var stopped = awaitTcpServer(https, port, auth, id, server -> "stopped".equals(server.getString("state")));
			assertEquals(2L, stopped.getLong("closedConnections"));
			assertNotNull(stopped.getLong("endedAt"));

			TCPServerConfig tlsConfig = tcpConfig(0);
			tlsConfig.setSsl(true).setClientAuth(ClientAuth.NONE)
					.setKeyStoreConfig(SslConfig.create(store, STORE_PASSWORD, "JKS").getKeyStoreConfig());
			tls = new TCPServer(app, tlsConfig);
			tls.onClientConnected(socket -> socket.handler(message -> socket.writeAndFlush(Unpooled.wrappedBuffer(reply))));
			assertNull(listen(tls));
			var secure = json(get(https, port, "tcp-servers/list", auth), 200).getJsonArray("servers").streamAsJsonObject()
					.filter(server -> server.getBoolean("tls")).findFirst().orElseThrow();
			String tlsId = secure.getString("id");
			int tlsPort = secure.getJsonObject("boundAddress").getInteger("port");
			try (SSLSocket socket = (SSLSocket) ssl.getSocketFactory().createSocket("127.0.0.1", tlsPort)) {
				socket.setSoTimeout(5000);
				socket.startHandshake();
				socket.getOutputStream().write(data);
				assertArrayEquals(reply, socket.getInputStream().readNBytes(reply.length));
				var sample = awaitTcpServer(https, port, auth, tlsId, server ->
						server.getLong("bytesRead") > data.length && server.getLong("bytesWritten") > reply.length);
				assertEquals(1L, sample.getLong("activeConnections"));
				assertEquals(0L, sample.getLong("errorCount"));
				try (Socket invalid = new Socket("127.0.0.1", tlsPort)) {
					invalid.getOutputStream().write("plain fixture".getBytes(StandardCharsets.UTF_8));
					var rejectedTls = awaitTcpServer(https, port, auth, tlsId, server -> server.getLong("closedConnections") == 1);
					var errors = rejectedTls.getJsonObject("errors");
					assertEquals(1L, errors.getLong("tlsHandshake"), rejectedTls::encode);
					assertEquals(0L, errors.getLong("channel"), rejectedTls::encode);
					assertEquals(1L + errors.getLong("write"), rejectedTls.getLong("errorCount"), rejectedTls::encode);
				}
			}
		} finally {
			for (var server : new TCPServer[]{ plain, tls, failed }) {
				if (server != null) server.stop();
			}
			try {
				stop(app);
			} finally {
				for (var server : new TCPServer[]{ plain, tls, failed }) {
					if (server != null) assertTrue(server.getEventLoopGroup().awaitTermination(8, TimeUnit.SECONDS));
				}
			}
		}
	}

	private static TCPServerConfig tcpConfig(int port) {
		var config = new TCPServerConfig();
		config.setHost("127.0.0.1").setPort(port).setWorkerThreads(1);
		return config;
	}

	private static Throwable listen(TCPServer server) throws Exception {
		var bound = new CompletableFuture<Throwable>();
		server.listen(result -> bound.complete(result.cause()));
		return bound.get(5, TimeUnit.SECONDS);
	}

	private static byte[] tcpFrame(int code) {
		var frame = new TCPMessage().setCode(code).serialize().toComBuff();
		try {
			return ByteBufUtil.getBytes(frame);
		} finally {
			frame.release();
		}
	}

	private static JsonObject awaitTcpServer(HttpClient https, int port, String auth, String id,
			Predicate<JsonObject> condition) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
		do {
			var sample = json(get(https, port, tcpServerPath(id), auth), 200).getJsonObject("server");
			if (condition.test(sample)) return sample;
			Thread.sleep(30);
		} while (System.nanoTime() < deadline);
		return fail("TCP listener did not reach the expected state: " + id);
	}

	private static String tcpServerPath(String id) {
		return "tcp-servers/detail?id=" + URLEncoder.encode(id, StandardCharsets.UTF_8);
	}

	@Test
	void httpServerInventoryMeasuresRequestsResponsesAndAborts() throws Exception {
		Path userFile = temporary.resolve("user.wli");
		ManagementUserRepository.createUserFile(userFile, USER_NAME, PASSWORD.toCharArray());
		Path store = createKeyStore();
		ManagementApplication app = application(userFile);
		configureTls(app, store);
		HttpServer fixture = null, failed = null;
		try (HttpClient https = HttpClient.newBuilder().sslContext(trust(store)).connectTimeout(Duration.ofSeconds(5)).build()) {
			var started = start(app);
			assertTrue(started.succeeded(), () -> String.valueOf(started.cause()));
			int port = app.getEndPointConfig().getPort();
			String auth = basic(USER_NAME, PASSWORD);
			var config = httpConfig(0).setRootPath("/mgt").setHandle100ContinueAutomatically(true);
			var router = new HttpRouter(app);
			var unfinished = new CompletableFuture<Void>();
			router.route(HttpMethod.GET, "/slow-fixture").handler(ctx ->
					app.timer(ignored -> HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "ok"), 75));
			router.route(HttpMethod.GET, "/bad-fixture").handler(ctx ->
					HttpUtil.endResponse(ctx.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR, "fixture failure"));
			router.route(HttpMethod.GET, "/missing-fixture").handler(ctx ->
					HttpUtil.endResponse(ctx.response(), HttpResponseStatus.NOT_FOUND));
			router.route(HttpMethod.POST, "/post-fixture").handler(ctx ->
					HttpUtil.endResponse(ctx.response(), HttpResponseStatus.CREATED));
			router.route(HttpMethod.GET, "/abort-fixture").handler(ctx -> unfinished.complete(null));
			fixture = new HttpServer(app, config).requestHandler(router);
			assertNull(listenHttp(fixture));

			assertEquals(401, get(https, port, "http-servers/list", null).statusCode());
			var listing = json(get(https, port, "http-servers/list", auth), 200);
			assertFalse(listing.getBoolean("partial"));
			var rows = listing.getJsonArray("servers");
			assertEquals(2, rows.size());
			assertTrue(rows.streamAsJsonObject().anyMatch(server -> server.getBoolean("tls")
					&& server.getJsonObject("address").getInteger("port") == port));
			var row = rows.streamAsJsonObject().filter(server -> !server.getBoolean("tls")).findFirst().orElseThrow();
			assertEquals(app.id(), row.getString("nodeId"));
			assertEquals("application", row.getString("kind"));
			assertEquals("listening", row.getString("state"));
			assertEquals("/mgt", row.getString("rootPath"));
			assertEquals(0, row.getJsonObject("configuredAddress").getInteger("port"));
			int fixturePort = row.getJsonObject("address").getInteger("port");
			assertTrue(fixturePort > 0);
			assertEquals("127.0.0.1", row.getJsonObject("boundAddress").getString("host"));
			assertEquals(0L, row.getLong("requests"));
			assertEquals(0, row.getJsonObject("statusCodes").size());
			assertNull(row.getDouble("avgResponseMs"));
			assertNull(row.getDouble("maxResponseMs"));
			String path = httpServerPath(row.getString("id"));
			assertEquals(401, get(https, port, path, null).statusCode());
			assertEquals("invalid_http_server_id", json(get(https, port, "http-servers/detail", auth), 400).getString("error"));
			assertEquals("http_server_not_found",
					json(get(https, port, httpServerPath(app.id() + ":" + UUID.randomUUID()), auth), 404).getString("error"));

			try (HttpClient plain = HttpClient.newHttpClient()) {
				assertEquals(200, fixtureGet(plain, fixturePort, "slow-fixture"));
				assertEquals(404, fixtureGet(plain, fixturePort, "missing-fixture"));
				assertEquals(500, fixtureGet(plain, fixturePort, "bad-fixture"));
			}
			try (Socket socket = new Socket("127.0.0.1", fixturePort)) {
				socket.setSoTimeout(4000);
				BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
				socket.getOutputStream().write(("POST /mgt/post-fixture HTTP/1.1\r\nHost: localhost\r\n"
						+ "Expect: 100-continue\r\nContent-Length: 1\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
				assertTrue(reader.readLine().startsWith("HTTP/1.1 100"));
				String header;
				do {
					header = reader.readLine();
				} while (header != null && !header.isEmpty());
				socket.getOutputStream().write('x');
				assertTrue(reader.readLine().startsWith("HTTP/1.1 201"));
			}
			try (Socket socket = new Socket("127.0.0.1", fixturePort)) {
				socket.getOutputStream().write("GET /mgt/abort-fixture HTTP/1.1\r\nHost: localhost\r\n\r\n"
						.getBytes(StandardCharsets.US_ASCII));
				unfinished.get(4, TimeUnit.SECONDS);
				var inflight = json(get(https, port, path, auth), 200).getJsonObject("server");
				assertEquals(1L, inflight.getLong("inFlightRequests"));
			}
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
			JsonObject measured;
			do {
				measured = json(get(https, port, path, auth), 200).getJsonObject("server");
			} while (measured.getLong("abortedRequests") == 0 && System.nanoTime() < deadline);
			assertEquals(5L, measured.getLong("requests"));
			assertEquals(4L, measured.getLong("completedRequests"));
			assertEquals(1L, measured.getLong("abortedRequests"));
			assertEquals(0L, measured.getLong("inFlightRequests"));
			assertEquals(5L, measured.getLong("requestsInWindow"));
			assertEquals(60, measured.getInteger("rateWindowSeconds"));
			assertEquals(5.0 / 60, measured.getDouble("requestsPerSecond"), 1e-9);
			assertEquals(2L, measured.getLong("errorCount"));
			assertEquals(1L, measured.getLong("clientErrorResponses"));
			assertEquals(1L, measured.getLong("serverErrorResponses"));
			var statuses = measured.getJsonObject("statusCodes");
			assertEquals(4, statuses.size(), statuses::encode);
			for (String status : new String[]{ "200", "201", "404", "500" }) assertEquals(1L, statuses.getLong(status));
			assertTrue(measured.getDouble("avgResponseMs") > 0);
			assertTrue(measured.getDouble("maxResponseMs") >= 60);
			assertTrue(measured.getDouble("maxResponseMs") >= measured.getDouble("avgResponseMs"));

			failed = new HttpServer(app, httpConfig(fixturePort));
			assertInstanceOf(java.net.BindException.class, listenHttp(failed));
			var rejected = json(get(https, port, "http-servers/list", auth), 200).getJsonArray("servers").streamAsJsonObject()
					.filter(server -> "failed".equals(server.getString("state"))).findFirst().orElseThrow();
			assertEquals(1L, rejected.getLong("bindErrors"));
			assertNotNull(rejected.getLong("endedAt"));
			var stopped = new CompletableFuture<Void>();
			fixture.stopGracefully().onSuccess(stopped::complete).onFailure(stopped::completeExceptionally);
			stopped.get(4, TimeUnit.SECONDS);
			assertEquals("stopped", json(get(https, port, path, auth), 200).getJsonObject("server").getString("state"));
		} finally {
			for (HttpServer server : new HttpServer[]{ fixture, failed }) {
				if (server != null) {
					server.stop();
					server.getWorkerGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
				}
			}
			stop(app);
		}
	}

	private static int fixtureGet(HttpClient client, int port, String route) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/mgt/" + route))
				.timeout(Duration.ofSeconds(4)).build();
		return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
	}

	private static HttpServerConfig httpConfig(int port) {
		var config = new HttpServerConfig().setHost("127.0.0.1").setPort(port);
		config.setWorkerThreads(1);
		return config;
	}

	private static Throwable listenHttp(HttpServer server) throws Exception {
		var bound = new CompletableFuture<Throwable>();
		server.listen(result -> bound.complete(result.cause()));
		return bound.get(5, TimeUnit.SECONDS);
	}

	private static String httpServerPath(String id) {
		return "http-servers/detail?id=" + URLEncoder.encode(id, StandardCharsets.UTF_8);
	}

	@Test
	void clusterInspectionKeepsReadingsWhenOnePeerDoesNotReply() throws Exception {
		Path userFile = temporary.resolve("user.wli");
		ManagementUserRepository.createUserFile(userFile, USER_NAME, PASSWORD.toCharArray());
		Path store = createKeyStore();
		String clusterName = "management-test-" + UUID.randomUUID();
		int discoveryPort = freePort();
		ManagementApplication app = application(userFile);
		app.getAppRookConfig().setTelemetryConfig(new TelemetryConfig(1, null, null, new LiveTraffic(120, 10, 16, 64, null)));
		configureTls(app, store);
		configureCluster(app, clusterName, discoveryPort, false);
		try (HttpClient https = HttpClient.newBuilder().sslContext(trust(store))
					.connectTimeout(Duration.ofSeconds(5)).build();
				ClusterPeer discovery = new ClusterPeer(clusterName, discoveryPort, true);
				ClusterPeer silent = new ClusterPeer(clusterName, discoveryPort, false)) {
			AsyncResult<AppRookApplication> deployed = start(app);
			assertTrue(deployed.succeeded(), () -> String.valueOf(deployed.cause()));
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
			while (System.nanoTime() < deadline && !connectedPeers(app, discovery.id, silent.id)) {
				Thread.sleep(50);
			}
			assertTrue(connectedPeers(app, discovery.id, silent.id), "Expected both peer communication sockets");
			int port = app.getEndPointConfig().getPort();
			String auth = basic(USER_NAME, PASSWORD);
			assertEquals(401, get(https, port, "cluster/topology", null).statusCode());
			assertEquals(401, get(https, port, "nodes/list", null).statusCode());
			assertEquals(401, get(https, port, "nodes/detail?nodeId=" + app.id(), null).statusCode());

			JsonObject topology = json(get(https, port, "cluster/topology", auth), 200);
			assertEquals(clusterName, topology.getString("clusterName"));
			assertEquals("clustered", topology.getString("mode"));
			assertEquals("HTTP", topology.getString("discoveryType"));
			assertEquals(app.id(), topology.getString("localNodeId"));
			assertEquals(2, topology.getJsonArray("links").size());
			assertTrue(node(topology, discovery.id).getBoolean("httpDiscoveryServer"));
			assertEquals("ManagementApp", node(topology, app.id()).getString("role"));
			assertEquals(port, node(topology, app.id()).getJsonObject("httpEndpoint").getInteger("port"));
			assertEquals("connected", node(topology, silent.id).getString("communication"));

			JsonObject listing = json(get(https, port, "nodes/list", auth), 200);
			assertEquals(3, listing.getJsonArray("nodes").size());
			assertEquals("silent", node(listing, silent.id).getString("name"));
			var legacyResponse = get(https, port, "nodes/healthCheck", auth);
			assertEquals(200, legacyResponse.statusCode());
			assertEquals("no-store", legacyResponse.headers().firstValue("Cache-Control").orElseThrow());
			var legacyHealth = new JsonArray(legacyResponse.body());
			assertEquals(3, legacyHealth.size(), legacyHealth::encode);
			assertTrue(legacyHealth.streamAsJsonObject().anyMatch(node ->
					silent.id.equals(node.getString("nodeId")) && "timeout".equals(node.getString("status"))));
			JsonObject allHealth = json(get(https, port, "nodes/health", auth), 200);
			assertEquals(3, allHealth.getJsonArray("nodes").size(), allHealth::encode);
			assertTrue(allHealth.getLong("observedAt") > 0);
			assertTrue(allHealth.getBoolean("partial"), allHealth::encode);
			assertEquals("healthy", node(allHealth, app.id()).getString("status"));
			assertEquals("healthy", node(allHealth, discovery.id).getString("status"));
			assertEquals("timeout", node(allHealth, silent.id).getString("status"));
			assertNull(node(allHealth, silent.id).getValue("runtime"));

			JsonObject detail = json(get(https, port, "nodes/detail?nodeId=" + discovery.id, auth), 200);
			assertEquals(discovery.id, detail.getJsonObject("node").getString("nodeId"));
			assertEquals("healthy", detail.getJsonObject("health").getString("status"));
			JsonObject runtime = detail.getJsonObject("health").getJsonObject("runtime");
			assertTrue(runtime.getLong("uptimeMs") >= 0);
			assertNotNull(runtime.getString("javaVersion"));
			JsonObject silentDetail = json(get(https, port, "nodes/detail?nodeId=" + silent.id, auth), 200);
			assertEquals(silent.id, silentDetail.getJsonObject("node").getString("nodeId"));
			assertEquals("timeout", silentDetail.getJsonObject("health").getString("status"));
			JsonObject targeted = json(get(https, port, "nodes/health?nodeId=" + discovery.id, auth), 200);
			assertFalse(targeted.getBoolean("partial"));
			assertEquals(1, targeted.getJsonArray("nodes").size());
			assertEquals("healthy", node(targeted, discovery.id).getString("status"));
			assertEquals("node_not_found", json(get(https, port, "nodes/detail?nodeId=missing", auth), 404).getString("error"));
			assertEquals("nodeId_required", json(get(https, port, "nodes/health?nodeId=", auth), 400).getString("error"));
			verifyClusterConsumers(app, https, port, auth, discovery, silent);
			verifyClusterQueues(app, https, port, auth, discovery, silent);
			var tcp = json(get(https, port, "tcp-servers/list", auth), 200);
			assertFalse(tcp.getBoolean("partial"), tcp::encode);
			assertEquals(3, tcp.getJsonArray("servers").size());
			JsonObject peerTcp = tcp.getJsonArray("servers").streamAsJsonObject()
					.filter(server -> silent.id.equals(server.getString("nodeId"))).findFirst().orElseThrow();
			String peerTcpPath = tcpServerPath(peerTcp.getString("id"));
			assertEquals("cluster_communication", peerTcp.getString("kind"));
			var peerTcpDetail = json(get(https, port, peerTcpPath, auth), 200).getJsonObject("server");
			assertEquals(silent.id, peerTcpDetail.getString("nodeId"));
			assertEquals("listening", peerTcpDetail.getString("state"));
			var http = json(get(https, port, "http-servers/list", auth), 200);
			assertFalse(http.getBoolean("partial"), http::encode);
			assertEquals(3, http.getJsonArray("servers").size());
			assertTrue(http.getJsonArray("servers").streamAsJsonObject().anyMatch(server ->
					discovery.id.equals(server.getString("nodeId")) && "cluster_discovery".equals(server.getString("kind"))));
			var peerHttp = http.getJsonArray("servers").streamAsJsonObject()
					.filter(server -> silent.id.equals(server.getString("nodeId"))).findFirst().orElseThrow();
			String peerHttpPath = httpServerPath(peerHttp.getString("id"));
			assertEquals(silent.id, json(get(https, port, peerHttpPath, auth), 200).getJsonObject("server").getString("nodeId"));
			var traffic = json(get(https, port, "traffic/snapshot", auth), 200);
			assertFalse(traffic.getBoolean("partial"), traffic::encode);
			assertEquals(3, traffic.getJsonArray("nodes").size());
			assertTrue(traffic.getBoolean("mixedWindows"));
			assertNull(traffic.getValue("windowSeconds"));
			assertEquals(120, node(traffic, app.id()).getInteger("windowSeconds"));
			assertEquals(300, node(traffic, discovery.id).getInteger("windowSeconds"));
			assertTrafficWindow(traffic, app.id(), discovery.id, "TCP", 120, 10);
			assertTrafficWindow(traffic, discovery.id, app.id(), "TCP", 300, 5);
			assertTrafficWindow(traffic, app.id(), discovery.id, "EVENTBUS", 300, 5);
			assertTrue(hasTrafficLink(traffic, app.id(), discovery.id, "EVENTBUS"), traffic::encode);
			assertTrue(hasTrafficLink(traffic, app.id(), discovery.id, "TCP"), traffic::encode);
			assertTrue(hasTrafficLink(traffic, discovery.id, app.id(), "TCP"), traffic::encode);
			verifyCaches(app, https, port, auth, discovery, silent);
			var partialTraffic = json(get(https, port, "traffic/snapshot", auth), 200);
			assertTrue(partialTraffic.getBoolean("partial"));
			assertEquals(silent.id, partialTraffic.getJsonArray("unobservedNodes").getJsonObject(0).getString("nodeId"));
			assertEquals("timeout", partialTraffic.getJsonArray("unobservedNodes").getJsonObject(0).getString("status"));
			assertEquals("timeout", node(partialTraffic, silent.id).getString("status"));
			assertNull(node(partialTraffic, silent.id).getValue("windowSeconds"));
			assertEquals("observed", node(partialTraffic, discovery.id).getString("status"));
			assertTrue(hasTrafficLink(partialTraffic, app.id(), discovery.id, "EVENTBUS"));
			assertTrue(hasTrafficLink(partialTraffic, discovery.id, app.id(), "TCP"));
			var partialHttp = json(get(https, port, "http-servers/list", auth), 200);
			assertTrue(partialHttp.getBoolean("partial"));
			assertEquals(2, partialHttp.getJsonArray("servers").size());
			assertEquals(silent.id, partialHttp.getJsonArray("unobservedNodes").getJsonObject(0).getString("nodeId"));
			assertEquals("timeout", partialHttp.getJsonArray("unobservedNodes").getJsonObject(0).getString("status"));
			assertEquals("http_server_observation_incomplete", json(get(https, port, peerHttpPath, auth), 503).getString("error"));
			var partialTcp = json(get(https, port, "tcp-servers/list", auth), 200);
			assertTrue(partialTcp.getBoolean("partial"));
			assertEquals(2, partialTcp.getJsonArray("servers").size());
			assertEquals(silent.id, partialTcp.getJsonArray("unobservedNodes").getJsonObject(0).getString("nodeId"));
			assertEquals("timeout", partialTcp.getJsonArray("unobservedNodes").getJsonObject(0).getString("status"));
			assertEquals("tcp_server_observation_incomplete", json(get(https, port, peerTcpPath, auth), 503).getString("error"));
			var partial = json(get(https, port, queuePath("REPLICATED:cluster queue:fixture"), auth), 200);
			assertTrue(partial.getBoolean("partial"));
			var publishedQueue = partial.getJsonObject("queue");
			assertEquals("timeout", node(publishedQueue, silent.id).getString("status"));
			assertNull(node(publishedQueue, silent.id).getValue("depth"));
			assertEquals(1L, node(publishedQueue, discovery.id).getLong("depth"));
			assertEquals("queue_observation_incomplete",
					json(get(https, port, queuePath("LOCAL:" + silent.id + ":peer-queue"), auth), 503).getString("error"));
			var report = json(get(https, port, consumerPath(SHARED_TOPIC), auth), 200);
			assertTrue(report.getBoolean("partial"));
			var partiallyObserved = report.getJsonObject("consumer");
			assertEquals("partial", partiallyObserved.getString("status"));
			assertEquals(2, partiallyObserved.getJsonArray("nodeIds").size());
			assertEquals("timeout", node(partiallyObserved, silent.id).getString("status"));
			assertNull(node(partiallyObserved, silent.id).getValue("metrics"));
			assertEquals(2L, node(partiallyObserved, discovery.id).getJsonObject("metrics").getLong("receivedMessages"));
			var onlyAdvertised = json(get(https, port, consumerPath(PEER_ONLY_TOPIC), auth), 200).getJsonObject("consumer");
			assertEquals("unavailable", onlyAdvertised.getString("status"));
			assertNull(onlyAdvertised.getValue("metrics"));
			assertEquals("consumer_observation_incomplete",
					json(get(https, port, consumerPath("fixture:unknown"), auth), 503).getString("error"));
			app.eventBus().consumer(SHARED_TOPIC, request -> {});
			app.eventBus().consumer(SHARED_TOPIC, request -> {});
			var impact = json(get(https, port, "nodes/maintenance-impact?nodeId=" + discovery.id, auth), 200);
			assertTrue(impact.getBoolean("partial"));
			assertTrue(impact.getJsonArray("issues").streamAsJsonObject().anyMatch(issue ->
					silent.id.equals(issue.getString("nodeId")) && "consumers".equals(issue.getString("section"))
							&& "timeout".equals(issue.getString("reason"))));
			var shared = impact.getJsonArray("consumers").streamAsJsonObject()
					.filter(row -> SHARED_TOPIC.equals(row.getString("topic"))).findFirst().orElseThrow();
			assertEquals("cluster", shared.getString("scope"));
			assertEquals(List.of(app.id()), shared.getJsonArray("activeAlternativeNodeIds").getList(String.class));
			assertEquals(List.of(app.id()), shared.getJsonArray("clusterReachableAlternativeNodeIds").getList(String.class));
			var local = shared.getJsonArray("alternativeNodes").streamAsJsonObject()
					.filter(row -> app.id().equals(row.getString("nodeId"))).findFirst().orElseThrow();
			assertEquals("local", local.getString("communication"));
			assertEquals(2, local.getInteger("registrationCount"));
			var missing = shared.getJsonArray("alternativeNodes").streamAsJsonObject()
					.filter(row -> silent.id.equals(row.getString("nodeId"))).findFirst().orElseThrow();
			assertNull(missing.getValue("registrationCount"));
		} finally {
			stop(app);
		}
	}

	@Test
	void trafficSnapshotDistinguishesZeroAndLowerBoundFromTransportFailure() throws Exception {
		Path userFile = temporary.resolve("user.wli");
		ManagementUserRepository.createUserFile(userFile, USER_NAME, PASSWORD.toCharArray());
		Path store = createKeyStore();
		ManagementApplication app = application(userFile);
		app.getAppRookConfig().setTelemetryConfig(new TelemetryConfig(1, null, null, new LiveTraffic(60, 5, 1, 2, null)));
		configureTls(app, store);
		try (HttpClient https = HttpClient.newBuilder().sslContext(trust(store)).build()) {
			var started = start(app);
			assertTrue(started.succeeded(), () -> String.valueOf(started.cause()));
			int port = app.getEndPointConfig().getPort();
			String auth = basic(USER_NAME, PASSWORD);
			var diagnostics = app.trafficDiagnostics();
			var ingress = diagnostics.enableGateway(peer -> null, CountryData.NOT_CONFIGURED);
			var zero = json(get(https, port, "traffic/snapshot", auth), 200);
			assertFalse(zero.getBoolean("partial"));
			assertEquals("observed", node(zero, app.id()).getString("status"));
			assertEquals(0L, zero.getJsonArray("gatewayIngress").getJsonObject(0).getLong("requests"));
			assertEquals(0, zero.getJsonArray("links").size());

			ingress.record(NetUtil.createInetAddressFromIpAddressString("127.0.0.1"));
			ingress.record(NetUtil.createInetAddressFromIpAddressString("192.0.2.2"));
			var bounded = json(get(https, port, "traffic/snapshot", auth), 200);
			var gateway = bounded.getJsonArray("gatewayIngress").getJsonObject(0);
			assertTrue(bounded.getBoolean("partial"));
			assertTrue(gateway.getBoolean("truncated"));
			assertTrue(gateway.getBoolean("uniqueIpsLowerBound"));
			assertEquals(2L, gateway.getLong("requests"));
			assertEquals(1L, gateway.getLong("uniqueIps"));
			assertFalse(bounded.encode().contains("192.0.2.2"));
			assertFalse(bounded.encode().contains("127.0.0.1"));
			diagnostics.record(app.id(), "x".repeat(TrafficDiagnostics.MAX_REPORT_BYTES), TrafficDiagnostics.Protocol.TCP, 42);
			var tooLarge = json(get(https, port, "traffic/snapshot", auth), 200);
			assertTrue(tooLarge.getBoolean("partial"));
			assertEquals("too_large", node(tooLarge, app.id()).getString("status"));
			assertEquals("too_large", tooLarge.getJsonArray("unobservedNodes").getJsonObject(0).getString("status"));
			assertEquals(0, tooLarge.getJsonArray("gatewayIngress").size());
		} finally {
			stop(app);
		}
	}

	private static void assertTrafficWindow(JsonObject traffic, String from, String to, String protocol, int window, int bucket) {
		var edge = traffic.getJsonArray("links").streamAsJsonObject().filter(link -> from.equals(link.getString("fromNodeId"))
				&& to.equals(link.getString("toNodeId")) && protocol.equals(link.getString("protocol"))).findFirst().orElseThrow();
		assertEquals(window, edge.getInteger("windowSeconds"));
		assertEquals(bucket, edge.getInteger("bucketSeconds"));
		assertEquals(edge.getLong("total") * 60.0 / window, edge.getDouble("ratePerMinute"), 0.000001);
	}

	private static boolean hasTrafficLink(JsonObject traffic, String from, String to, String protocol) {
		return traffic.getJsonArray("links").streamAsJsonObject().anyMatch(link ->
				from.equals(link.getString("fromNodeId")) && to.equals(link.getString("toNodeId"))
						&& protocol.equals(link.getString("protocol")) && link.getDouble("ratePerMinute") > 0);
	}

	private static void verifyClusterConsumers(ManagementApplication app, HttpClient https, int port, String auth,
			ClusterPeer discovery, ClusterPeer silent) throws Exception {
		app.eventBus().publish(SHARED_TOPIC, "broadcast");
		for (ClusterPeer peer : new ClusterPeer[]{discovery, silent}) {
			var message = new EventBusMessage(peer == silent ? "remote-fail" : "remote-ok")
					.setTopic(SHARED_TOPIC).setCode(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST);
			var response = new CompletableFuture<AsyncResult<AbstractInteractMessage>>();
			app.eventBus().send(app.cluster().getNodeById(peer.id), message, 2000).onComplete(response::complete);
			assertEquals(peer != silent, response.get(5, TimeUnit.SECONDS).succeeded());
		}
		var listing = json(get(https, port, "consumers/list", auth), 200);
		assertFalse(listing.getBoolean("partial"));
		assertEquals(2, consumer(listing, SHARED_TOPIC).getJsonArray("nodeIds").size());
		var detail = json(get(https, port, consumerPath(SHARED_TOPIC), auth), 200).getJsonObject("consumer");
		assertEquals("active", detail.getString("status"));
		assertEquals(2, detail.getInteger("registrationCount"));
		assertEquals(4L, detail.getJsonObject("metrics").getLong("receivedMessages"));
		assertEquals(1L, detail.getJsonObject("metrics").getLong("errorCount"));
		assertEquals(2L, detail.getJsonObject("metrics").getLong("replyCount"));
		assertEquals(0L, node(detail, discovery.id).getJsonObject("metrics").getLong("errorCount"));
		assertEquals(1L, node(detail, silent.id).getJsonObject("metrics").getLong("errorCount"));
	}

	private static String body(EventBusMessage message) {
		var payload = message.getPayload();
		try {
			return payload.toString();
		} finally {
			payload.release();
		}
	}

	private static JsonObject consumer(JsonObject response, String topic) {
		return response.getJsonArray("consumers").streamAsJsonObject()
				.filter(item -> topic.equals(item.getString("topic"))).findFirst().orElseThrow();
	}

	private static String consumerPath(String topic) {
		return "consumers/detail?topic=" + URLEncoder.encode(topic, StandardCharsets.UTF_8);
	}

	private static void verifyClusterQueues(ManagementApplication app, HttpClient https, int port, String auth,
			ClusterPeer discovery, ClusterPeer silent) throws Exception {
		var queue = createQueue(app, new QueueCacheConfig<Object>("cluster queue:fixture", QueueCapacityMode.HOLD_EXISTING, 4));
		enqueue(queue, "replicated private entry");
		var cache = json(get(https, port, queuePath("REPLICATED:cluster queue:fixture"), auth), 200).getJsonObject("queue");
		assertEquals(1L, cache.getLong("depth"));
		assertEquals(app.id(), cache.getString("depthSourceNodeId"));
		assertEquals(1L, node(cache, silent.id).getLong("depth"));
		assertEquals(1L, node(cache, discovery.id).getLong("depth"));
		assertEquals(1L, json(get(https, port, queuePath("LOCAL:" + silent.id + ":peer-queue"), auth), 200)
				.getJsonObject("queue").getLong("depth"));

		var config = new CacheConfig<QueueEntryImpl>("remote job store").setCacheMode(CacheMode.PARTITIONED)
				.setStoreGroup(CacheGroup.nodeName("silent"));
		QueueWorker<QueueEntryImpl> worker = buildWorker(app, config);
		try {
			var stored = new CompletableFuture<AsyncResult<QueueEntryImpl>>();
			var job = AbstractQueueEntry.create("remote queued job");
			worker.getQueueCache().getCache().put(job.getId(), job).onComplete(stored::complete);
			var result = stored.get(8, TimeUnit.SECONDS);
			assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
			var listing = json(get(https, port, "queues/list", auth), 200);
			var details = json(get(https, port, queuePath(queue(listing, "fixture-worker").getString("id")), auth), 200)
					.getJsonObject("queue");
			assertEquals(silent.id, details.getString("depthSourceNodeId"), details::encode);
			assertEquals(1L, details.getLong("waiting"));
			assertEquals(0L, details.getLong("running"));
		} finally {
			shutdown(worker);
		}
	}

	private static QueueCache<Object> createQueue(AppRookApplication app, QueueCacheConfig<Object> config) throws Exception {
		var ready = new CompletableFuture<QueueCache<Object>>();
		app.caching().createOrGetQueueCache(config, ready::complete);
		return ready.get(8, TimeUnit.SECONDS);
	}

	private static void enqueue(QueueCache<Object> queue, String value) throws Exception {
		var ready = new CompletableFuture<AsyncResult<com.approok.cache.QueueEntry<Object>>>();
		queue.putVal(UUID.randomUUID().toString(), value).onComplete(ready::complete);
		var result = ready.get(8, TimeUnit.SECONDS);
		assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
	}

	private static QueueWorker<QueueEntryImpl> buildWorker(AppRookApplication app, CacheConfig<QueueEntryImpl> config) throws Exception {
		var ready = new CompletableFuture<QueueWorker<QueueEntryImpl>>();
		var worker = QueueWorker.create(app, "fixture-worker", config, 1, 30, 0, false);
		assertNotNull(worker);
		worker.build(ready::complete);
		return ready.get(8, TimeUnit.SECONDS);
	}

	private static void shutdown(QueueWorker<?> worker) throws Exception {
		worker.shutdownGracefully(0, 1, TimeUnit.SECONDS);
		worker.getWorkerEventLoopGroup().terminationFuture().get(5, TimeUnit.SECONDS);
	}

	private static JsonObject queue(JsonObject response, String name) {
		return response.getJsonArray("queues").streamAsJsonObject()
				.filter(item -> name.equals(item.getString("name"))).findFirst().orElseThrow();
	}

	private static String queuePath(String id) {
		return "queues/detail?id=" + URLEncoder.encode(id, StandardCharsets.UTF_8);
	}

	private static void verifyCaches(ManagementApplication app, HttpClient https, int port, String auth,
			ClusterPeer discovery, ClusterPeer silent) throws Exception {
		String partitionedId = "PARTITIONED:app cache:fixture";
		String remoteLocalId = "LOCAL:" + silent.id + ":peer-local:fixture";
		String emptyId = "LOCAL:" + app.id() + ":empty-fixture";
		var config = new CacheConfig<Object>("app cache:fixture").setCacheMode(CacheMode.PARTITIONED)
				.setStoreGroup(CacheGroup.nodeName("silent"));
		Cache<Object> partitioned = createCache(app, config);
		awaitWrite(partitioned, "private-cache-key-one");
		awaitWrite(partitioned, "private-cache-key-two");
		awaitWrite(createCache(app, new CacheConfig<>("replicated-fixture")), "private-cache-key-three");
		createCache(app, new CacheConfig<>("empty-fixture").setCacheMode(CacheMode.LOCAL));
		app.caching().createOrGetQueueCache(new QueueCacheConfig<>("queue-fixture").setCacheMode(CacheMode.LOCAL),
				ignored -> {});

		assertEquals(401, get(https, port, "caches/list", null).statusCode());
		assertEquals(401, get(https, port, cachePath(partitionedId), null).statusCode());
		JsonObject list = json(get(https, port, "caches/list", auth), 200);
		assertFalse(list.getBoolean("partial"));
		assertTrue(list.getJsonArray("caches").streamAsJsonObject().noneMatch(cache -> "queue-fixture".equals(cache.getString("name"))));
		assertEquals(2, list.getJsonArray("caches").streamAsJsonObject()
				.filter(cache -> "peer-local:fixture".equals(cache.getString("name"))).count());

		JsonObject partitionedDetail = json(get(https, port, cachePath(partitionedId), auth), 200).getJsonObject("cache");
		assertEquals(app.id(), partitionedDetail.getString("primaryNodeId"));
		assertEquals("ready", partitionedDetail.getString("primaryState"));
		assertEquals(silent.id, partitionedDetail.getJsonArray("storeNodeIds").getString(0));
		assertEquals(1, partitionedDetail.getJsonArray("storeNodeIds").size());
		assertFalse(node(partitionedDetail, app.id()).getBoolean("store"));
		assertNull(node(partitionedDetail, app.id()).getValue("entryCount"));
		assertEquals(2L, node(partitionedDetail, silent.id).getLong("entryCount"));
		assertEquals(1L, partitionedDetail.getLong("measuredStoreNodes"));
		assertEquals("idle", partitionedDetail.getJsonObject("replication").getString("state"));
		assertEquals(0L, partitionedDetail.getJsonObject("replication").getLong("pendingEntries"));
		assertFalse(partitionedDetail.encode().contains("private-cache-key"));
		assertFalse(partitionedDetail.encode().contains("private-cache-value"));

		JsonObject replicated = json(get(https, port, cachePath("REPLICATED:replicated-fixture"), auth), 200).getJsonObject("cache");
		for (String id : new String[]{app.id(), discovery.id, silent.id}) {
			assertEquals(1L, node(replicated, id).getLong("entryCount"));
		}
		JsonObject empty = json(get(https, port, cachePath(emptyId), auth), 200).getJsonObject("cache");
		assertEquals(0L, node(empty, app.id()).getLong("entryCount"));
		JsonObject remoteLocal = json(get(https, port, cachePath(remoteLocalId), auth), 200).getJsonObject("cache");
		assertEquals(1L, node(remoteLocal, silent.id).getLong("entryCount"));
		assertEquals("cache_not_found", json(get(https, port, cachePath("REPLICATED:missing"), auth), 404).getString("error"));
		assertEquals("invalid_cache_id", json(get(https, port, "caches/detail", auth), 400).getString("error"));

		silent.holdCacheReports();
		JsonObject incomplete = json(get(https, port, cachePath(replicated.getString("id")), auth), 200);
		assertTrue(incomplete.getBoolean("partial"));
		assertEquals(silent.id, incomplete.getJsonArray("unobservedNodes").getJsonObject(0).getString("nodeId"));
		JsonObject cache = incomplete.getJsonObject("cache");
		assertEquals("degraded", cache.getJsonObject("replication").getString("state"));
		assertEquals("timeout", node(cache, silent.id).getString("status"));
		assertNull(node(cache, silent.id).getValue("entryCount"));
		assertEquals(1L, node(cache, discovery.id).getLong("entryCount"));
		assertEquals("cache_observation_incomplete",
				json(get(https, port, cachePath(remoteLocalId), auth), 503).getString("error"));
	}

	private static Cache<Object> createCache(AppRookApplication app, CacheConfig<Object> config) throws Exception {
		var created = new CompletableFuture<Cache<Object>>();
		app.caching().createOrGetCache(config, created::complete);
		return created.get(8, TimeUnit.SECONDS);
	}

	private static void awaitWrite(Cache<Object> cache, String key) throws Exception {
		var write = new CompletableFuture<AsyncResult<Object>>();
		cache.put(key, "private-cache-value").onComplete(write::complete);
		var result = write.get(8, TimeUnit.SECONDS);
		assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
	}

	private static String cachePath(String id) {
		return "caches/detail?id=" + URLEncoder.encode(id, StandardCharsets.UTF_8);
	}

	private static boolean connectedPeers(ManagementApplication app, String... ids) {
		for (String id : ids) {
			var peer = app.cluster().getNodeById(id);
			if (peer == null || peer.getComSocket() == null || !peer.getComSocket().isActive()) {
				return false;
			}
		}
		return true;
	}

	private static JsonObject json(HttpResponse<String> response, int status) {
		assertEquals(status, response.statusCode(), response.body());
		assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(null));
		return new JsonObject(response.body());
	}

	private static JsonObject node(JsonObject response, String nodeId) {
		return response.getJsonArray("nodes").streamAsJsonObject()
				.filter(entry -> nodeId.equals(entry.getString("nodeId"))).findFirst().orElseThrow();
	}

	private static int freePort() throws Exception {
		try (ServerSocket socket = new ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))) {
			return socket.getLocalPort();
		}
	}

	private static void configureCluster(AppRookApplication app, String name, int discoveryPort, boolean discoveryServer)
			throws Exception {
		var config = new ClusterConfig(name);
		var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(freePort(), "127.0.0.1"));
		// These peers exchange telemetry samples and remote worker entries as cache values.
		communication.setAllowedSerializedTypes(java.util.Set.of(
				com.approok.core.telemetry.WiTelemetryMessage.class.getName(),
				com.approok.core.telemetry.WiTelemetryType.class.getName(),
				QueueEntryImpl.class.getName(), AbstractQueueEntry.class.getName(),
				com.approok.core.type.QueueEntryStatus.class.getName()));
		communication.getServerConfig().setWorkerThreads(1);
		config.setCommunicationSpiConfig(communication);
		var discovery = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP);
		if (discoveryServer) {
			var endpoint = new HttpDiscoveryServerConfig().setHost("127.0.0.1").setPort(discoveryPort).setRootPath("/dsc");
			endpoint.setWorkerThreads(1);
			discovery.setHttpDiscoveryServerConfig(endpoint);
		} else {
			discovery.setDiscoveryServerAddress("http://127.0.0.1:" + discoveryPort + "/dsc/");
		}
		config.setDiscoverySpiConfig(discovery);
		app.getAppRookConfig().setSecurityProfile(com.approok.core.app.SecurityProfile.DEVELOPMENT);
		app.setClusterConfig(config);
		app.setEventBusConfig(new EventBusConfig().withAccessEntry(AccessEntry.any()));
	}

	private final class ClusterPeer implements AutoCloseable {
		final Process process;
		final String id;
		final Path cachePaused;

		ClusterPeer(String clusterName, int discoveryPort, boolean discoveryServer) throws Exception {
			String binary = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
			String java = Path.of(System.getProperty("java.home"), "bin", binary).toString();
			String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
			Path log = temporary.resolve(discoveryServer ? "discovery.log" : "silent.log");
			Path ready = temporary.resolve(discoveryServer ? "discovery.id" : "silent.id");
			cachePaused = ready.resolveSibling(ready.getFileName() + ".cache-paused");
			process = new ProcessBuilder(java, "-Dio.netty.eventLoopThreads=2", "-cp", classpath,
					PeerProcess.class.getName(), clusterName, Integer.toString(discoveryPort),
					Boolean.toString(discoveryServer), ready.toString())
					.redirectErrorStream(true).redirectOutput(log.toFile()).start();
			boolean initialized = false;
			try {
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
				while (System.nanoTime() < deadline && process.isAlive() && !Files.exists(ready)) {
					Thread.sleep(50);
				}
				if (!Files.exists(ready)) {
					fail("Cluster peer did not start:\n" + Files.readString(log));
				}
				id = Files.readString(ready);
				initialized = true;
			} finally {
				if (!initialized) close();
			}
		}

		void holdCacheReports() throws Exception {
			process.getOutputStream().write(1);
			process.getOutputStream().flush();
			long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
			while (System.nanoTime() < deadline && !Files.exists(cachePaused) && process.isAlive()) {
				Thread.sleep(25);
			}
			assertTrue(Files.exists(cachePaused), "Peer did not pause its cache reports");
		}

		@Override
		public void close() throws Exception {
			process.destroyForcibly();
			assertTrue(process.waitFor(5, TimeUnit.SECONDS));
		}
	}

	public static final class PeerProcess {
		public static void main(String[] args) throws Exception {
			boolean discoveryServer = Boolean.parseBoolean(args[2]);
			AppRookConfig runtime = AppRookConfig.defaultConfig();
			runtime.setContextThreadCount(1);
			runtime.setWorkerThreadCount(1);
			runtime.setCachePersistenceDirectory(null);
			var app = new EventBusApplication(discoveryServer ? "discovery" : "silent", runtime);
			app.logger(Logger.create().addConsoleOutputProvider());
			configureCluster(app, args[0], Integer.parseInt(args[1]), discoveryServer);
			var ready = new CompletableFuture<AsyncResult<AppRookApplication>>();
			app.deploy(ready::complete);
			AsyncResult<AppRookApplication> result = ready.get(15, TimeUnit.SECONDS);
			if (result.failed()) throw new IllegalStateException("Peer deployment failed", result.cause());
			if (!discoveryServer) {
				String health = NodeHealth.topic(app.id());
				app.eventBus().removeConsumer(health);
				app.eventBus().consumer(health, request -> {});
				app.eventBus().consumer(PEER_ONLY_TOPIC, request -> {});
				var http = new HttpServer(app, httpConfig(0)).requestHandler(new HttpRouter(app));
				if (listenHttp(http) != null) throw new IllegalStateException("Peer HTTP fixture did not bind");
			}
			app.eventBus().consumer(SHARED_TOPIC, request -> {
				switch (body(request)) {
					case "remote-fail" -> request.replyFail("fixture remote failure");
					case "remote-ok" -> request.replySuccess("fixture remote success");
					default -> {}
				}
			});
			awaitWrite(createCache(app, new CacheConfig<>("peer-local:fixture").setCacheMode(CacheMode.LOCAL)), "peer fixture");
			enqueue(createQueue(app, new QueueCacheConfig<Object>("peer-queue").setCacheMode(CacheMode.LOCAL)), "peer entry");
			Path file = Path.of(args[3]);
			Path staging = Files.writeString(file.resolveSibling(file.getFileName() + ".tmp"), app.id());
			Files.move(staging, file);
			if (System.in.read() >= 0) {
				String topic = CacheDiagnostics.topic(app.id());
				app.eventBus().removeConsumer(topic);
				app.eventBus().consumer(topic, request -> {});
				String queueTopic = QueueDiagnostics.topic(app.id());
				app.eventBus().removeConsumer(queueTopic);
				app.eventBus().consumer(queueTopic, request -> {});
				String consumerTopic = ConsumerDiagnostics.topic(app.id());
				app.eventBus().removeConsumer(consumerTopic);
				app.eventBus().consumer(consumerTopic, request -> {});
				String tcpTopic = TCPServerDiagnostics.topic(app.id());
				app.eventBus().removeConsumer(tcpTopic);
				app.eventBus().consumer(tcpTopic, request -> {});
				String httpTopic = HttpServerDiagnostics.topic(app.id());
				app.eventBus().removeConsumer(httpTopic);
				app.eventBus().consumer(httpTopic, request -> {});
				String trafficTopic = TrafficDiagnostics.topic(app.id());
				app.eventBus().removeConsumer(trafficTopic);
				app.eventBus().consumer(trafficTopic, request -> {});
				Files.createFile(file.resolveSibling(file.getFileName() + ".cache-paused"));
				System.in.read();
			}
		}
	}

	private static ManagementApplication application(Path userFile) {
		return application(userFile, runtime -> new ManagementApplication("wilabs-management", runtime));
	}

	private static ManagementApplication application(Path userFile, Function<AppRookConfig, ManagementApplication> factory) {
		AppRookConfig runtime = AppRookConfig.defaultConfig();
		runtime.setContextThreadCount(1);
		runtime.setWorkerThreadCount(1);
		runtime.setCachePersistenceDirectory(null);
		ManagementApplication app = factory.apply(runtime);
		app.logger(Logger.create());
		app.setClusterConfig(new ClusterConfig("management-test"));
		app.setClustered(false);
		app.setEventBusConfig(new EventBusConfig());
		HttpServerConfig endpoint = new HttpServerConfig().setHost("127.0.0.1").setPort(0).setRootPath("/mgt");
		endpoint.setWorkerThreads(1);
		app.setEndPointConfig(endpoint);
		app.getManagementConfig().setUserFile(userFile.toString());
		return app;
	}

	private static AsyncResult<AppRookApplication> start(ManagementApplication app) throws Exception {
		var ready = new CompletableFuture<AsyncResult<AppRookApplication>>();
		app.deploy(ready::complete);
		return ready.get(10, TimeUnit.SECONDS);
	}

	private static void stop(ManagementApplication app) throws Exception {
		if (app.webServer() != null) {
			if (app.webServer().isListening()) {
				var stopped = new CompletableFuture<AsyncResult<Void>>();
				app.webServer().stopGracefully().onComplete(stopped::complete);
				assertTrue(stopped.get(10, TimeUnit.SECONDS).succeeded());
			}
			app.webServer().getWorkerGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
		}
		if (app.cluster() != null) {
			app.cluster().stop(ignored -> {});
		}
		app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
		app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
	}

	private Path createKeyStore() throws Exception {
		Path store = temporary.resolve("management.jks");
		String binary = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
		String keytool = Path.of(System.getProperty("java.home"), "bin", binary).toString();
		Path log = temporary.resolve("keytool.log");
		Process generate = new ProcessBuilder(keytool, "-genkeypair", "-alias", "management-test", "-keyalg", "RSA",
				"-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1", "-validity", "2", "-storetype", "JKS",
				"-keystore", store.toString(), "-storepass", STORE_PASSWORD, "-keypass", STORE_PASSWORD, "-noprompt")
				.redirectErrorStream(true).redirectOutput(log.toFile()).start();
		try {
			assertTrue(generate.waitFor(20, TimeUnit.SECONDS));
			assertEquals(0, generate.exitValue(), () -> "Failed to generate test certificate at " + log);
			return store;
		} finally {
			if (generate.isAlive()) generate.destroyForcibly();
		}
	}

	private static void configureTls(ManagementApplication app, Path store) {
		app.getEndPointConfig().setSsl(true);
		app.getEndPointConfig().setSslConfiguration(
				SslConfig.create(store, STORE_PASSWORD, "JKS", store, STORE_PASSWORD, "JKS"));
	}

	private static SSLContext trust(Path store) throws Exception {
		KeyStore trust = KeyStore.getInstance("JKS");
		try (var stream = Files.newInputStream(store)) {
			trust.load(stream, STORE_PASSWORD.toCharArray());
		}
		TrustManagerFactory managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
		managers.init(trust);
		SSLContext ssl = SSLContext.getInstance("TLS");
		ssl.init(null, managers.getTrustManagers(), null);
		return ssl;
	}

	private static Path setupCodeFile(Path userFile) {
		return Path.of(userFile + ".setup-code");
	}

	private static void assertOwnerOnly(Path file) throws Exception {
		var posix = Files.getFileAttributeView(file, PosixFileAttributeView.class);
		if (posix != null) {
			assertEquals(PosixFilePermissions.fromString("rw-------"), posix.readAttributes().permissions());
		}
		var acl = Files.getFileAttributeView(file, AclFileAttributeView.class);
		if (acl != null) {
			var allowed = acl.getAcl().stream().filter(entry -> entry.type() == AclEntryType.ALLOW).toList();
			assertFalse(allowed.isEmpty());
			var owner = acl.getOwner();
			assertTrue(allowed.stream().allMatch(entry -> entry.principal().equals(owner)));
		}
	}

	private static HttpResponse<String> submitSetup(HttpClient client, int port, String origin, String code,
			String confirmation) throws Exception {
		String body = "userName=" + URLEncoder.encode(USER_NAME, StandardCharsets.UTF_8)
				+ "&setupCode=" + URLEncoder.encode(code, StandardCharsets.UTF_8)
				+ "&password=" + URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8)
				+ "&confirmPassword=" + URLEncoder.encode(confirmation, StandardCharsets.UTF_8);
		var request = HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + port + "/mgt/ui/setup/"))
				.timeout(Duration.ofSeconds(5)).header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(body));
		if (origin != null) request.header("Origin", origin);
		return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static String basic(String username, String password) {
		return "Basic " + Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
	}

	private static HttpResponse<String> get(HttpClient client, int port, String path, String authorization)
			throws Exception {
		var request = HttpRequest.newBuilder(URI.create("https://127.0.0.1:" + port + "/mgt/" + path))
				.timeout(Duration.ofSeconds(5));
		if (authorization != null) request.header("Authorization", authorization);
		return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
}
