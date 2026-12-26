package com.approok.core.eventbus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.approok.cache.CacheDiagnostics;
import com.approok.cache.InfrastructureHistorySampler;
import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterMessaging;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.NodeHealth;
import com.approok.core.cluster.NodeGcHistory;
import com.approok.core.cluster.NodeResourceBuffer;
import com.approok.core.cluster.NodeResourceSample;
import com.approok.core.collection.QueueList;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.http.HttpServerDiagnostics;
import com.approok.core.socket.spi.ComRequestWrapper;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.CommTimeoutException;
import com.approok.core.socket.tcp.TCPServerDiagnostics;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.socket.tcp.TcpMemoryBudget;
import com.approok.core.telemetry.InfrastructureHistoryConfig;
import com.approok.core.telemetry.TelemetryNodeHealth;
import com.approok.core.telemetry.RuntimeTracer;
import com.approok.core.telemetry.TraceContext;
import com.approok.core.traffic.GatewaySourceHistory;
import com.approok.core.traffic.TrafficDiagnostics;
import com.approok.core.traffic.TrafficTrendCounters;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.traffic.ResourcePerformanceCounters;
import com.approok.core.traffic.TrafficDiagnostics.Protocol;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.NodeType;
import com.approok.core.type.QueueCapacityMode;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.utils.Nodes;
import com.approok.core.worker.QueueDiagnostics;
import io.netty.util.concurrent.ScheduledFuture;

/**
 * Dispatches topic messages within one runtime and, for a clustered bus, between nodes.
 * Obtain it from a deployed context. Use {@code publish} for a one-way notification or
 * {@code request} when one consumer must reply. Local handlers can run inline.
 *
 * {@snippet :
 * import com.approok.core.eventbus.EventBus;
 * import com.approok.core.json.JsonObject;
 *
 * static void queryStatus(EventBus bus) {
 *     bus.consumer("status", request -> request.replySuccess(new JsonObject().put("ready", true)));
 *     bus.requestNoneQueue("status", new JsonObject(), reply -> {
 *         if (reply.succeeded()) {
 *             System.out.println(reply.getBodyAsJsonObject().getBoolean("ready"));
 *         }
 *     });
 * }
 * }
 * @author muharrem ugurelli
 */
public class EventBus extends ClusterMessaging {

	private static final int HTTP_DISCOVERY_FALLBACK_DELAY_MS = 1_000;

	private final Consumers localConsumers;
	private final Map<String, Consumer> exclusiveConsumers = new HashMap<>();

	/** Random source used when choosing among available consumer nodes. */
	protected Random random = new Random();

	private volatile EventBusConfig config;
	private final EventBusConfig.SessionValidation sessionValidation;

	private EventBusSecurity eventBusSecurity;

	/** Whether system consumers have been initialized and dispatch is enabled. */
	protected boolean initialized = false;

	/** Whether routing and consumer announcements use a cluster. */
	protected boolean clustered = false;

	/** Context that owns this bus. */
	protected Context context;

	private final Map<String, TopicQueue> queue;
	private final Object localReplyLock = new Object();
	private Map<LocalReply, ScheduledFuture<?>> pendingLocalReplies = new HashMap<>();

	/**
	 * Creates a cluster-backed bus using the cluster's context. Initialize it before dispatch.
	 *
	 * @param cluster cluster that supplies transport and discovery
	 * @param config bus timeouts and queue settings
	 */
	public EventBus(Cluster cluster, EventBusConfig config) {
		super(cluster);
		this.context = cluster.getContext();
		this.clustered = true;
		this.config = config;
		this.sessionValidation = config == null ? null : config.bindSessionPolicy(config.getSessionValidation());
		this.queue = new ConcurrentHashMap<>();
		this.localConsumers = new Consumers();
		this.eventBusSecurity = new EventBusSecurity(this);
	}

	/**
	 * Creates a local bus for a context without a cluster.
	 *
	 * @param context hosting application context
	 * @param config bus settings
	 */
	public EventBus(Context context, EventBusConfig config) {
		super(null);
		this.context = context;
		this.config = config;
		this.sessionValidation = config == null ? null : config.bindSessionPolicy(config.getSessionValidation());
		this.queue = new ConcurrentHashMap<>();
		this.localConsumers = new Consumers();
		this.eventBusSecurity = new EventBusSecurity(this);
	}

	/**
	 * Registers system consumers and enables dispatch. Call during application deployment.
	 *
	 * @param clustered runtime mode supplied during initialization. The constructor selects the actual bus mode
	 */
	public synchronized void init(boolean clustered) {
		if (resourcesClosed) throw new IllegalStateException("Event bus has been stopped");
		if (initialized) return;
		try {
			registerSystemConsumers();
			initialized = true;
		} catch (RuntimeException | Error failure) {
			close();
			throw failure;
		}
	}

	private NodeGcHistory gcHistory;
	private NodeResourceSample.Sampler resourceSampler;
	private NodeResourceBuffer resourceBuffer;
	private boolean resourcesClosed;
	private volatile InfrastructureHistorySampler infrastructureHistory;

	/** Stops application-owned history sources during normal application shutdown. */
	public synchronized void closeResourceHistory() {
		if (resourcesClosed) return;
		resourcesClosed = true;
		if (resourceBuffer != null) resourceBuffer.close();
		if (resourceSampler != null) resourceSampler.close();
		if (gcHistory != null) gcHistory.close();
		if (infrastructureHistory != null) infrastructureHistory.close();
	}

	/** Releases this bus's pending local reply timers and history sources during application shutdown. */
	public synchronized void close() {
		Map<LocalReply, ScheduledFuture<?>> pending;
		synchronized (localReplyLock) {
			pending = pendingLocalReplies;
			pendingLocalReplies = null;
		}
		if (pending != null) {
			pending.forEach((reply, timer) -> {
				reply.discard();
				timer.cancel(false);
			});
		}
		closeResourceHistory();
	}

	/** Transport adapter for inbound bus messages and remote consumer registration events. */
	protected EventBusComMessageHandler eventBusComHandler = new EventBusComMessageHandler() {

		@Override
		public void nodeLeft(ClusterNode node) {

			if (getContext().getAttributes().containsKey("isHttpDiscoveryServer")
					&& (Boolean) getContext().attribute("isHttpDiscoveryServer") == true) {
				getCluster().getDiscoverySpi().getEventBusRegistryService().unregisterConsumer(node.id());
			}
		}

		@Override
		public void messageReceived(AbstractInteractMessage message) {
			EventBusMessage eventBusMessage = (EventBusMessage) message;

			String requestNodeId = message.getNodeId();

			boolean validation = isSessionTopic(eventBusMessage.getTopic());
			if (validation) {
				if (!clustered || !initialized || resourcesClosed || !(message.getSocket() instanceof TCPMessageSocket socket)
						|| !getCommunicationSpi().isCurrentClusterSender(message)) return;
				var route = SessionRoute.bind(getCluster(), sessionValidation, eventBusMessage,
						getCluster().getNodeById(requestNodeId), socket, false);
				if (route == null) return;
				eventBusMessage.bindSessionReply(route);
				eventBusMessage.setNodeId(getContext().id());
			}
			if (validation || getEventBusSecurity().checkAccessPremission(requestNodeId)) {
				var registration = localConsumers.findByTopic(eventBusMessage.getTopic());

				if (registration != null) {
					if (validation && registration.getKey().isSystem()) return;
					boolean sourceHistory = GatewaySourceHistory.topic(getContext().id()).equals(eventBusMessage.getTopic());
					boolean telemetryHealth = TelemetryNodeHealth.topic(getContext().id()).equals(eventBusMessage.getTopic());
					boolean resourceHistory = NodeResourceBuffer.topic(getContext().id()).equals(eventBusMessage.getTopic());
					boolean performance = PerformanceTrendCounters.topic(getContext().id()).equals(eventBusMessage.getTopic())
							|| ResourcePerformanceCounters.isTopic(eventBusMessage.getTopic(), getContext().id());
					boolean infrastructureHistory = InfrastructureHistorySampler.topic(getContext().id()).equals(eventBusMessage.getTopic());
					boolean gatewayInspection = isGatewayRouteInspection(eventBusMessage.getTopic());
					boolean mqttInspection = getContext().nodeType() == NodeType.MqttBrokerApp
							&& mqttBrokerInspectionTopic(getContext().id()).equals(eventBusMessage.getTopic());
					if ((sourceHistory || telemetryHealth || resourceHistory || performance || infrastructureHistory || gatewayInspection || mqttInspection)
							&& !isManagementPeer(message, requestNodeId)) {
						eventBusMessage.replyFail("Telemetry inspection is restricted to Management peers");
						return;
					}
					if (message.getSocket() instanceof TCPMessageSocket socket && requestNodeId != null
							&& requestNodeId.equals(socket.clusterPeerId())
							&& !TrafficDiagnostics.topic(getContext().id()).equals(eventBusMessage.getTopic())
							&& !TrafficTrendCounters.topic(getContext().id()).equals(eventBusMessage.getTopic()) && !sourceHistory
							&& !telemetryHealth && !resourceHistory && !performance && !infrastructureHistory && !gatewayInspection && !mqttInspection) {
						getContext().trafficDiagnostics().record(requestNodeId, getContext().id(), Protocol.EVENTBUS, 1);
					}
					eventBusMessage.setNodeId(getContext().getId());
					eventBusMessage.repliedNode(getContext().getName());
					// Access and management checks must run before admission can reveal a response.
					if (!eventBusMessage.isOneWay() && getContext().tcpMemoryBudget().overloaded()) {
						eventBusMessage.replyFail(TcpMemoryBudget.rejection());
						return;
					}
					try {
						dispatch(registration, eventBusMessage);
					} catch (RuntimeException failure) {
						// Preserve one-way delivery and streams that have already sent a first reply.
						if (eventBusMessage.isOneWay() || eventBusMessage.isTerminated()
								|| eventBusMessage.getStatus() != AsyncMessageStatus.CREATED) throw failure;
						var rejection = new IllegalStateException("Remote event bus consumer failed");
						rejection.setStackTrace(new StackTraceElement[0]);
						eventBusMessage.replyFail(rejection);
					}
				} else {
					// No consumer registered on this node for the requested topic.
					// Keep failure semantics but don't spam stdout with stacktraces.
					eventBusMessage.replyFail(new Throwable("No consumer found on the target node"));
				}
			} else {
				String topic = eventBusMessage.getTopic();
				String failMessage = "Access denied! For Node:" + requestNodeId + " Consumer - > "
						+ topic;
				Throwable failure = new Throwable(failMessage);
				if (topic == null || !getConfig().getQuietUnhandledDeniedTopics().contains(topic)
						|| localConsumers.containTopic(topic)) {
					System.out.println(failure);
				}
				eventBusMessage.replyFail(failure);
			}

		}

		@Override
		public void remoteConsumerRegistered(AbstractInteractMessage message) {

			if (message instanceof TCPMessage) {

				if (getContext().getAttributes().containsKey("isHttpDiscoveryServer")
						&& (Boolean) getContext().attribute("isHttpDiscoveryServer") == true) {
					getCluster().getDiscoverySpi().getEventBusRegistryService()
							.registerConsumer(message.getPayload().toString(), message.getNodeId());
				}

				processMessageQueue(message.getPayload().toString(), true);
			}
		}

	};

	private boolean isManagementPeer(AbstractInteractMessage message, String nodeId) {
		if (nodeId == null || !(message.getSocket() instanceof TCPMessageSocket socket)
			|| !nodeId.equals(socket.clusterPeerId()) || getCluster() == null) return false;
		var peer = getCluster().getNodeById(nodeId);
		return peer != null && peer.nodeType() == NodeType.ManagementApp;
	}

	/**
	 * Returns the adapter used by the cluster transport to forward incoming bus traffic.
	 *
	 * @return this bus's transport adapter
	 */
	public EventBusComMessageHandler getEventBusComMessageHandler() {
		return eventBusComHandler;
	}

	/**
	 * Answers a remote check for a local consumer of the requested topic.
	 *
	 * @param request consumer discovery request to reply to
	 */
	public void hasConsumer(TCPMessage request) {
		try {
			request.setCode(TcpMessageCode.TCP_COM_EVENT_BUS_FOUND_CONSUMER);

			if (localConsumers.containTopic(request.getPayload().toString())) {
				request.replySuccess(true);
			} else {
				request.replySuccess(false);
			}
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Registers the internal system information consumers. The topics use the
	 * node ID followed by {@code -system-prop} for system properties and
	 * {@code -node-env} for environment variables, or {@code -node-health} for a runtime sample.
	 */
	private void registerSystemConsumers() {
		var resourceConfig = getContext().getAppRookConfig().getTelemetryConfig();
		var infrastructure = infrastructureHistory = InfrastructureHistorySampler.start(getContext().caching(),
				resourceConfig == null ? null : resourceConfig.infrastructureHistory(), getContext().getWorkerEventLoopGroup());
		systemConsumer(InfrastructureHistorySampler.topic(getContext().id()), request -> getContext().runOnWorker(ignored -> {
			Buffer body = request.getPayload();
			try {
				var page = new JsonObject(body.toString());
				long after = page.getLong("after", 0);
				int limit = page.getInteger("limit", InfrastructureHistoryConfig.MAX_REPORT_SAMPLES);
				Buffer encoded = infrastructure.page(getContext().id(), after, limit,
						page.getBoolean("includeCacheRates", false), page.getBoolean("includeQueueRates", false),
						page.getBoolean("includeQueueWorkers", false), page.getBoolean("includeProducerHistory", false));
				try { request.replySuccess(encoded); }
				finally { encoded.release(); }
			} catch (RuntimeException unavailable) {
				if (!request.isTerminated()) request.replyFail("Infrastructure history unavailable");
			} finally { if (body != null) body.release(); }
		}));
		var performance = getContext().performanceHistory();
		systemConsumer(PerformanceTrendCounters.topic(getContext().id()), request -> getContext().runOnWorker(ignored -> {
			Buffer body = request.getPayload();
			try {
				var range = Json.decodeValue(body, TrafficTrendCounters.Range.class);
				var report = performance == null ? new PerformanceTrendCounters.Report(new PerformanceTrendCounters.Settings(false, false), null)
						: performance.report(getContext().id(), range);
				Buffer encoded = Json.encodeToBuffer(report);
				try {
					if (encoded.length() <= TrafficDiagnostics.MAX_REPORT_BYTES) request.replySuccess(encoded);
					else request.replyFail(TrafficDiagnostics.REPORT_TOO_LARGE);
				} finally { encoded.release(); }
			} catch (Exception failure) {
				if (!request.isTerminated()) request.replyFail("Performance history inspection failed");
			} finally { if (body != null) body.release(); }
		}));
		var resourcePerformance = performance == null ? null : performance.resources();
		String nodeId = getContext().id();
		systemConsumer(ResourcePerformanceCounters.topic(nodeId), request -> getContext().runOnWorker(ignored -> {
			Buffer body = request.getPayload();
			try {
				var range = Json.decodeValue(body, TrafficTrendCounters.Range.class);
				var report = resourcePerformance == null ? new ResourcePerformanceCounters.Report(nodeId, null,
						new PerformanceTrendCounters.Settings(false, false), false, List.of()) : resourcePerformance.report(nodeId, range);
				Buffer encoded = Json.encodeToBuffer(report);
				try {
					if (encoded.length() <= TrafficDiagnostics.MAX_REPORT_BYTES) request.replySuccess(encoded);
					else request.replyFail(TrafficDiagnostics.REPORT_TOO_LARGE);
				} finally { encoded.release(); }
			} catch (RuntimeException failure) {
				if (!request.isTerminated()) request.replyFail("Resource performance inspection failed");
			} finally { if (body != null) body.release(); }
		}));
		var resourceHistory = resourceBuffer = new NodeResourceBuffer(resourceConfig);
		gcHistory = NodeGcHistory.start(resourceConfig == null ? null : resourceConfig.resourceHistory(), getContext().getWorkerEventLoopGroup());
		var resources = resourceSampler = NodeResourceSample.startSampler(resourceConfig == null ? null : resourceConfig.nodeResources(),
				getContext().getWorkerEventLoopGroup(), resourceHistory);
		systemConsumer(NodeResourceBuffer.topic(getContext().id()), request -> {
			Buffer input = request.getPayload();
			try {
				var selection = new JsonObject(input.toString());
				long after = selection.getLong("after", 0);
				Long gcAfter = selection.getLong("gcAfter");
				if (after < 0 || gcAfter != null && gcAfter < 0) throw new IllegalArgumentException("Invalid resource history cursor");
				Buffer output = Json.encodeToBuffer(resourceHistory.report(getContext().id(), after, gcAfter == null ? null : gcHistory.report(gcAfter)));
				try {
					if (output.length() <= NodeResourceBuffer.MAX_REPORT_BYTES) request.replySuccess(output);
					else request.replyFail("Resource history report exceeds its limit");
				} finally { output.release(); }
			} catch (Exception failed) {
				if (!request.isTerminated()) request.replyFail("Resource history report unavailable");
			} finally { if (input != null) input.release(); }
		});
		systemConsumer(NodeHealth.topic(getContext().id()), request -> {
			try {
				request.replySuccess(Json.encodeToBuffer(NodeHealth.sample(getContext().id(), resources.get())));
			} catch (Exception failure) {
				request.replyFail("Node health sample failed");
			}
		});

		systemConsumer(TelemetryNodeHealth.topic(getContext().id()), request -> {
			try {
				Buffer body = Json.encodeToBuffer(TelemetryNodeHealth.sample(getContext()));
				try {
					if (body.length() <= TelemetryNodeHealth.MAX_BYTES) request.replySuccess(body);
					else request.replyFail("Telemetry health response exceeded its limit");
				} finally { body.release(); }
			} catch (Exception failed) {
				if (!request.isTerminated()) request.replyFail("Could not read node telemetry health");
			}
		});

		systemConsumer(CacheDiagnostics.topic(getContext().id()), request -> getContext().runOnWorker(ignored -> {
			try {
				String name = request.getBodyAsJsonObject().getString("name");
				request.replySuccess(Json.encodeToBuffer(CacheDiagnostics.sample(getContext().caching(), name)));
			} catch (Exception failure) {
				request.replyFail("Cache inspection failed");
			}
		}));

		systemConsumer(QueueDiagnostics.topic(getContext().id()), request -> getContext().runOnWorker(ignored -> {
			Buffer body = request.getPayload();
			try {
				var selection = new JsonObject(body.toString());
				QueueDiagnostics.sample(getContext(), selection.getString("cacheName"), selection.getString("workerId"))
						.whenComplete((sample, failure) -> {
							if (failure != null) {
								request.replyFail("Queue inspection failed");
								return;
							}
							Buffer reply = Json.encodeToBuffer(sample);
							try {
								request.replySuccess(reply);
							} finally {
								reply.release();
							}
						});
			} catch (Exception failure) {
				request.replyFail("Queue inspection failed");
			} finally {
				if (body != null) body.release();
			}
		}));

		systemConsumer(ConsumerDiagnostics.topic(getContext().id()), request -> getContext().runOnWorker(ignored -> {
			Buffer body = request.getPayload();
			try {
				var selection = new JsonObject(body.toString());
				boolean applicationOnly = selection.getBoolean("applicationOnly", false);
				Buffer reply = applicationOnly ? ConsumerDiagnostics.maintenanceReport(getContext())
						: Json.encodeToBuffer(ConsumerDiagnostics.sample(getContext(), selection.getString("topic")));
				try {
					request.replySuccess(reply);
				} finally {
					reply.release();
				}
			} catch (Exception failure) {
				if (!request.isTerminated()) request.replyFail("Consumer inspection failed");
			} finally {
				if (body != null) body.release();
			}
		}));

		systemConsumer(TCPServerDiagnostics.topic(getContext().id()), request -> getContext().runOnWorker(ignored -> {
			Buffer body = request.getPayload();
			try {
				String listenerId = new JsonObject(body.toString()).getString("listenerId");
				Buffer reply = Json.encodeToBuffer(getContext().tcpServerDiagnostics().sample(getContext().id(), listenerId));
				try {
					request.replySuccess(reply);
				} finally {
					reply.release();
				}
			} catch (Exception failure) {
				if (!request.isTerminated()) request.replyFail("TCP listener inspection failed");
			} finally {
				if (body != null) body.release();
			}
		}));

		systemConsumer(HttpServerDiagnostics.topic(getContext().id()), request -> getContext().runOnWorker(ignored -> {
			Buffer body = request.getPayload();
			try {
				String listenerId = new JsonObject(body.toString()).getString("listenerId");
				Buffer reply = Json.encodeToBuffer(getContext().httpServerDiagnostics().sample(getContext().id(), listenerId));
				try {
					request.replySuccess(reply);
				} finally {
					reply.release();
				}
			} catch (Exception failure) {
				if (!request.isTerminated()) request.replyFail("HTTP listener inspection failed");
			} finally {
				if (body != null) body.release();
			}
		}));

		systemConsumer(TrafficDiagnostics.topic(getContext().id()), request -> getContext().runOnWorker(ignored -> {
			try {
				Buffer reply = getContext().trafficDiagnostics().encodeReport(getContext().id());
				if (reply == null) {
					request.replyFail(TrafficDiagnostics.REPORT_TOO_LARGE);
					return;
				}
				try {
					request.replySuccess(reply);
				} finally {
					reply.release();
				}
			} catch (Exception failure) {
				if (!request.isTerminated()) request.replyFail("Traffic inspection failed");
			}
		}));
		var telemetry = getContext().getAppRookConfig().getTelemetryConfig();
		if (getContext().nodeType() == NodeType.GatewayApp && telemetry != null
				&& telemetry.gatewayUniqueIp() != null && telemetry.gatewayUniqueIp().enabled()) {
			systemConsumer(GatewaySourceHistory.topic(getContext().id()), request -> getContext().runOnWorker(ignored -> {
				try {
					var history = getContext().trafficDiagnostics().gatewaySourceHistory();
					if (history == null) {
						request.replyFail("Gateway source history unavailable");
						return;
					}
					Buffer reply = Json.encodeToBuffer(history.report(getContext().id()));
					try {
						if (reply.length() > GatewaySourceHistory.MAX_REPORT_BYTES) request.replyFail(TrafficDiagnostics.REPORT_TOO_LARGE);
						else request.replySuccess(reply);
					} finally { reply.release(); }
				} catch (Exception failure) {
					if (!request.isTerminated()) request.replyFail("Gateway source history inspection failed");
				}
			}));
		}
		if (telemetry != null && telemetry.trends() != null && telemetry.trends().enabled()) {
			var counters = getContext().trafficDiagnostics().trends();
			systemConsumer(TrafficTrendCounters.topic(getContext().id()), request -> getContext().runOnWorker(ignored -> {
				Buffer body = request.getPayload();
				try {
					var range = Json.decodeValue(body, TrafficTrendCounters.Range.class);
					Buffer encoded = Json.encodeToBuffer(counters.report(getContext().id(), range));
					try {
						if (encoded.length() > TrafficDiagnostics.MAX_REPORT_BYTES) request.replyFail(TrafficDiagnostics.REPORT_TOO_LARGE);
						else request.replySuccess(encoded);
					} finally {
						encoded.release();
					}
				} catch (Exception failure) {
					if (!request.isTerminated()) request.replyFail("Traffic trend inspection failed");
				} finally {
					if (body != null) body.release();
				}
			}));
		}

		systemConsumer(getContext().getId() + "-system-prop", hndlr -> {
			try {
				hndlr.replySuccess(Json.encodeToBuffer(System.getProperties()));
			} catch (Exception e) {
				hndlr.replyFail(e);
			}

		});

		systemConsumer(getContext().getId() + "-node-env", hndlr -> {
			try {
				hndlr.replySuccess(Json.encodeToBuffer(System.getenv()));
			} catch (Exception e) {
				hndlr.replyFail(e);
			}

		});

	}

	/**
	 * Registers a topic handler on this node and initiates an announcement in clustered mode.
	 * The registration object is available before discovery acknowledges the announcement.
	 * @param topic address on which to receive messages
	 * @param handler callback for incoming messages
	 * @return the local registration
	 */
	public Consumer consumer(String topic, Handler<EventBusMessage> handler) {
		return registerConsumer(topic, handler, true);
	}

	/**
	 * Registers a topic handler with local documentation for its message contract.
	 *
	 * @param topic the event bus topic
	 * @param document the documentation attached to the route or handler
	 * @param handler the callback to invoke for this operation
	 * @return the registered consumer
	 */
	public Consumer consumer(String topic, ChannelDocument document, Handler<EventBusMessage> handler) {
		return registerConsumer(topic, handler, true, false, Objects.requireNonNull(document, "document"));
	}

	private Consumer systemConsumer(String topic, Handler<EventBusMessage> handler) {
		return registerConsumer(topic, handler, false);
	}

	private static final String GATEWAY_INSPECTION_SUFFIX = "-gateway-route-inspection";

	/** Returns the direct inspection topic for a gateway runtime. */
	public static String gatewayRouteInspectionTopic(String nodeId) { return nodeId + GATEWAY_INSPECTION_SUFFIX; }

	private boolean isGatewayRouteInspection(String topic) {
		String nodeId = getContext().id();
		return topic != null && topic.length() == nodeId.length() + GATEWAY_INSPECTION_SUFFIX.length()
				&& topic.startsWith(nodeId) && topic.endsWith(GATEWAY_INSPECTION_SUFFIX);
	}

	/** Installs the gateway-local read-only handler. Cluster delivery requires an authenticated Management peer. */
	public ConsumerRegistration registerGatewayRouteInspection(Handler<EventBusMessage> handler) {
		if (getContext().nodeType() != NodeType.GatewayApp) throw new IllegalStateException("Gateway context required");
		return registerLocalInspection(gatewayRouteInspectionTopic(getContext().id()), handler);
	}

	/** Returns the direct inspection topic for an MQTT broker runtime. */
	public static String mqttBrokerInspectionTopic(String nodeId) { return nodeId + "-mqtt-broker-inspection"; }

	/** Installs the MQTT broker's read-only handler for authenticated Management peers. */
	public ConsumerRegistration registerMqttBrokerInspection(Handler<EventBusMessage> handler) {
		if (getContext().nodeType() != NodeType.MqttBrokerApp) throw new IllegalStateException("MQTT broker context required");
		return registerLocalInspection(mqttBrokerInspectionTopic(getContext().id()), handler);
	}

	private ConsumerRegistration registerLocalInspection(String topic, Handler<EventBusMessage> handler) {
		Objects.requireNonNull(handler, "handler");
		Consumer consumer = Consumer.create(UUID.randomUUID().toString(), topic, getContext().id());
		consumer.system();
		synchronized (localConsumers) {
			if (localConsumers.containTopic(topic)) throw new IllegalStateException("Inspection topic already registered: " + topic);
			localConsumers.put(consumer, handler);
			exclusiveConsumers.put(topic, consumer);
		}
		return () -> {
			synchronized (localConsumers) {
				if (exclusiveConsumers.remove(topic, consumer)) localConsumers.remove(consumer);
			}
		};
	}

	/** An owned EventBus registration. Close it to release its topic on this node. */
	public interface ConsumerRegistration extends AutoCloseable {
		@Override
		void close();
	}

	/**
	 * Reserves a topic for one handler on this node until the returned registration closes.
	 * Existing topic handlers keep ownership and cause this call to fail.
	 * @param topic address to reserve
	 * @param handler callback for incoming messages
	 * @return a registration that releases only this handler
	 * @throws IllegalStateException if the address already has a handler
	 */
	public ConsumerRegistration consumerExclusive(String topic, Handler<EventBusMessage> handler) {
		return registerExclusiveConsumer(topic, handler, null);
	}

	/**
	 * Reserves a topic and attaches local documentation for the handler.
	 *
	 * @param topic the event bus topic
	 * @param document the documentation attached to the route or handler
	 * @param handler the callback to invoke for this operation
	 * @return the registration to close to release this topic
	 */
	public ConsumerRegistration consumerExclusive(String topic, ChannelDocument document, Handler<EventBusMessage> handler) {
		return registerExclusiveConsumer(topic, handler, Objects.requireNonNull(document, "document"));
	}

	private ConsumerRegistration registerExclusiveConsumer(String topic, Handler<EventBusMessage> handler,
			ChannelDocument document) {
		var consumer = registerConsumer(topic, handler, true, true, document);
		return () -> removeExclusiveConsumer(topic, consumer);
	}

	private Consumer registerConsumer(String topic, Handler<EventBusMessage> handler, boolean trackPerformance) {
		return registerConsumer(topic, handler, trackPerformance, false, null);
	}

	private Consumer registerConsumer(String topic, Handler<EventBusMessage> handler, boolean trackPerformance,
			boolean exclusive, ChannelDocument document) {
		if (isSessionTopic(topic) && getContext().nodeType() == NodeType.AuthApp) {
			if (!trackPerformance) throw new IllegalArgumentException("Reserved system topic");
			exclusive = true;
		}
		String id = UUID.randomUUID().toString();
		Consumer consumer = Consumer.create(id, topic, getContext().id());
		consumer.setDocument(document);
		if (!trackPerformance) consumer.system();
		var performance = trackPerformance ? getContext().performanceHistory() : null;
		synchronized (localConsumers) {
			if (exclusiveConsumers.containsKey(topic) || (exclusive && localConsumers.containTopic(topic))) {
				throw new IllegalStateException("EventBus topic already registered: " + topic);
			}
			Objects.requireNonNull(handler, "handler");
			consumer.trackPerformance(performance);
			localConsumers.put(consumer, handler);
			if (exclusive) {
				exclusiveConsumers.put(topic, consumer);
				// Send the initial announcement before a concurrent removal can send its withdrawal.
				try {
					announceConsumer(consumer);
				} catch (RuntimeException failure) {
					try {
						removeExclusiveConsumer(topic, consumer);
					} catch (RuntimeException cleanup) {
						failure.addSuppressed(cleanup);
					}
					throw failure;
				}
				return consumer;
			}
		}
		announceConsumer(consumer);
		return consumer;
	}

	private void announceConsumer(Consumer consumer) {
		if (clustered) {
			consumer.announce(context, null, registration -> {
				if (registration.succeeded()) {
					context.logger().info("Consumer registered -> " + consumer);
				} else {
					context.logger().info("Consumer register failed -> " + registration.cause());
				}
			});
		}
	}

	/**
	 * Removes local registrations for a topic.
	 * @param topic address to remove
	 */
	public void removeConsumer(String topic) {
		synchronized (localConsumers) {
			var exclusive = exclusiveConsumers.get(topic);
			if (exclusive != null) {
				removeExclusiveConsumer(topic, exclusive);
			} else {
				boolean removed = localConsumers.keySet().removeIf(consumer -> {
					if (!consumer.getTopic().equals(topic)) return false;
					consumer.stopPerformance();
					return true;
				});
				if (removed) withdrawConsumer(topic);
			}
		}
	}

	/**
	 * Removes a specific local registration returned by {@link #consumer(String, Handler)}.
	 * Other handlers on the topic keep their registrations and cluster announcements.
	 * @param registration registration to remove
	 */
	public void removeConsumerRegistration(Consumer registration) {
		synchronized (localConsumers) {
			String topic = registration.getTopic();
			if (exclusiveConsumers.get(topic) == registration) {
				removeExclusiveConsumer(topic, registration);
			} else if (localConsumers.remove(registration) != null) {
				registration.stopPerformance();
				if (!localConsumers.containTopic(topic)) {
					withdrawConsumer(topic);
				}
			}
		}
	}

	private void removeExclusiveConsumer(String topic, Consumer registration) {
		synchronized (localConsumers) {
			if (exclusiveConsumers.get(topic) != registration) {
				return;
			}
			exclusiveConsumers.remove(topic);
			localConsumers.remove(registration);
			registration.stopPerformance();
			withdrawConsumer(topic);
		}
	}

	private void withdrawConsumer(String topic) {
		if (!clustered) return;
		if (Boolean.TRUE.equals(context.getAttributes().get("isHttpDiscoveryServer"))) {
			getCluster().getDiscoverySpi().getEventBusRegistryService().unregisterConsumer(topic, context.id());
		}
		var message = consumerRegistryMessage(TcpMessageCode.TCP_COM_EVENT_BUS_UNREGISTER_CONSUMER, topic);
		for (var node : Nodes.getRemoteNodes(context)) {
			getCommunicationSpi().send(node, message, null);
		}
	}

	private static TCPMessage consumerRegistryMessage(int code, String topic) {
		var payload = Buffer.buffer(topic);
		try {
			return new TCPMessage().setCode(code).setPayload(payload);
		} finally {
			payload.release();
		}
	}

	private void dispatch(Map.Entry<Consumer, Handler<EventBusMessage>> registration, EventBusMessage message) {
		String parent = message.getTraceparent();
		var runtime = getContext();
		var tracer = parent == null || runtime == null ? null : runtime.tracer();
		var span = tracer == null ? null : tracer.start(RuntimeTracer.Kind.EVENT_BUS, "receive", parent);
		var delivery = registration.getKey().traffic().begin(message.isOneWay());
		message.observeDelivery(delivery);
		boolean failed = true;
		boolean handlerThrew = false;
		try (var scope = TraceContext.enter(span == null ? parent : span.traceparent())) {
			registration.getValue().handle(message);
			failed = message.failed();
		} catch (RuntimeException | Error failure) {
			handlerThrew = true;
			delivery.fail();
			throw failure;
		} finally {
			delivery.finish(handlerThrew, failed);
			if (span != null) span.end(failed);
		}
	}

	/**
	 * Delivers a one-way message to a local handler if present and publishes to the cluster
	 * when clustered. A bus that has yet to initialize discards the call.
	 * @param eventBusMessage message with its destination topic set
	 */
	public void publish(EventBusMessage eventBusMessage) {
		if (!initialized || isSessionTopic(eventBusMessage.getTopic())) {
			return;
		}
		inheritTraceparent(eventBusMessage);
		eventBusMessage.oneWay(true);
		var localConsumer = localConsumers.findByTopic(eventBusMessage.getTopic());
		if (localConsumer != null) {
			dispatch(localConsumer, eventBusMessage);
		}

		if (clustered) {
			getCommunicationSpi().publish(eventBusMessage.setCode(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST));
		}
	}

	/**
	 * Publishes a one-way JSON object message. Local delivery can run inline.
	 *
	 * @param topic destination address
	 * @param message message payload
	 */
	public void publish(String topic, JsonObject message) {
		publish(new EventBusMessage(message).setTopic(topic));
	}

	/**
	 * Publishes a one-way text message. Local delivery can run inline.
	 *
	 * @param topic destination address
	 * @param message message payload
	 */
	public void publish(String topic, String message) {

		publish(new EventBusMessage(message).setTopic(topic));
	}

	/**
	 * Publishes a one-way buffer message. Local delivery can run inline.
	 *
	 * @param topic destination address
	 * @param message message payload
	 */
	public void publish(String topic, Buffer message) {

		publish(new EventBusMessage(message).setTopic(topic));
	}

	/**
	 * Sends to one consumer. A local dispatch and reply may run inline. While the bus is
	 * running, the first local reply is subject to the configured timeout. Expiry reports
	 * a failed message on the owning context's event loop. The requester ignores replies
	 * attempted after expiry. Without a cluster, a missing consumer fails the request immediately.
	 * A remote consumer that throws a runtime exception before replying returns a generic failure.
	 * A full topic queue applies {@link EventBusConfig#getQueueSizeMode()}. Each rejected or
	 * evicted request immediately receives a failed reply with cause message {@code QUEUE_FULL}.
	 * Queued requests that expire while waiting for a target are skipped. Expiry does not cancel
	 * work already dispatched. If remote transport fails, the callback receives a failed message.
	 * Invoke the request after initialization.
	 * Supply a response handler for lookup failures and queued results.
	 *
	 * @param eventBusMessage request with destination topic set
	 * @param enableQueue whether a cluster request can wait for an unavailable consumer
	 * @param preferLocalConsumer whether to dispatch immediately to a matching local consumer
	 * @param replyHandler callback for the reply or failed outcome
	 */
	public void request(EventBusMessage eventBusMessage, boolean enableQueue, boolean preferLocalConsumer,
			Handler<EventBusMessage> replyHandler) {

		if (!initialized) {
			return;
		}
		String caller = inheritTraceparent(eventBusMessage);
		eventBusMessage.oneWay(false);
		Handler<EventBusMessage> responseHandler = replyHandler == null || eventBusMessage.getTraceparent() == null
				? replyHandler : reply -> {
					try (var scope = TraceContext.enter(caller)) {
						replyHandler.handle(reply);
					}
				};
		if (getContext().tcpMemoryBudget().overloaded()) {
			if (responseHandler != null) responseHandler.handle(
					new EventBusMessage(TcpMemoryBudget.rejection()).setTopic(eventBusMessage.getTopic()));
			return;
		}
		if (isSessionTopic(eventBusMessage.getTopic())) {
			requestSession(eventBusMessage.copy(), responseHandler);
			return;
		}
		var localConsumer = localConsumers.findByTopic(eventBusMessage.getTopic());

		if (localConsumer != null && (preferLocalConsumer || !clustered)) {
			dispatchLocalRequest(localConsumer, eventBusMessage, responseHandler);
		} else if (!clustered) {
			if (responseHandler != null) {
				responseHandler.handle(new EventBusMessage(new IllegalStateException("No local consumer"))
						.setTopic(eventBusMessage.getTopic()));
			}
		} else {
			findTargetNode(eventBusMessage.getTopic(), hndlrFind -> {
				ClusterNode targetNode = hndlrFind;

				if (targetNode != null) {
					if (targetNode.id().equals(getContext().getId())) {
						var registration = localConsumers.findByTopic(eventBusMessage.getTopic());
						if (registration != null) {
							dispatchLocalRequest(registration, eventBusMessage, responseHandler);
						} else if (responseHandler != null) {
							responseHandler.handle(new EventBusMessage(new IllegalStateException("No local consumer"))
									.setTopic(eventBusMessage.getTopic()));
						}
						return;
					}

					getCommunicationSpi().send(targetNode,
							eventBusMessage.setCode(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST), getConfig().getTimeout(),
							handlerSend -> {
								if (responseHandler == null) {
									return;
								}
								if (handlerSend instanceof EventBusMessage) {
									responseHandler.handle((EventBusMessage) handlerSend);
								} else {
									// Timeout/send-failure paths deliver a TCPMessage; a raw cast
									// here throws ClassCastException inside the request-timeout
									// poller and kills it permanently.
									Throwable cause = handlerSend.cause() != null ? handlerSend.cause()
											: new Throwable("Request failed without cause for the topic -> "
													+ eventBusMessage.getTopic());
									responseHandler.handle(
											new EventBusMessage(cause).setTopic(eventBusMessage.getTopic()));
								}
							});
				} else if (enableQueue) {
					String topic = eventBusMessage.getTopic();
					queue.computeIfAbsent(topic, ignored -> new TopicQueue(
							getConfig().getRequestQueueSize(), getConfig().getQueueSizeMode()))
							.enqueue(eventBusMessage, responseHandler, getCommunicationSpi(), getConfig().getTimeout());
				} else if (responseHandler != null) {
					responseHandler.handle(new EventBusMessage(new Throwable(
							"No consumer in the cluster for the topic ->" + eventBusMessage.getTopic())));
				}
			});
		}
	}

	private void dispatchLocalRequest(Map.Entry<Consumer, Handler<EventBusMessage>> registration,
			EventBusMessage message, Handler<EventBusMessage> responseHandler) {
		LocalReply reply = responseHandler == null ? null : startLocalReply(message.getTopic(), responseHandler);
		message.setLocal(true);
		// Local inspection can still reply after application stop, without creating new timers.
		message.localHandler = reply == null ? responseHandler : reply;
		try {
			dispatch(registration, message);
		} catch (RuntimeException | Error failure) {
			if (reply != null && cancelLocalReply(reply)) reply.discard();
			throw failure;
		}
	}

	private LocalReply startLocalReply(String topic, Handler<EventBusMessage> responseHandler) {
		synchronized (localReplyLock) {
			if (pendingLocalReplies == null) return null;
			int timeout = getConfig().getTimeout();
			var reply = new LocalReply(this, responseHandler, timeout);
			var timer = getContext().getContextEventLoopGroup().schedule(
					() -> reply.expire(topic, timeout), timeout, TimeUnit.MILLISECONDS);
			pendingLocalReplies.put(reply, timer);
			return reply;
		}
	}

	private boolean cancelLocalReply(LocalReply reply) {
		ScheduledFuture<?> timer;
		synchronized (localReplyLock) {
			timer = pendingLocalReplies == null ? null : pendingLocalReplies.remove(reply);
		}
		if (timer == null) return false;
		timer.cancel(false);
		return true;
	}

	private record LocalReplyState(EventBus timerOwner, Handler<EventBusMessage> handler) {}

	private static final class LocalReply implements Handler<EventBusMessage> {
		private final AtomicReference<LocalReplyState> state;
		private final long deadlineNanos;

		LocalReply(EventBus owner, Handler<EventBusMessage> handler, int timeout) {
			state = new AtomicReference<>(new LocalReplyState(owner, handler));
			deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0, timeout));
		}

		@Override
		public void handle(EventBusMessage reply) {
			boolean terminal = reply.isTerminated();
			boolean afterDeadline = System.nanoTime() - deadlineNanos >= 0;
			var previous = state.getAndUpdate(current -> {
				if (!canAccept(current, afterDeadline)) return current;
				if (terminal) return null;
				// An explicit non-terminal reply leaves the existing inline reply stream open.
				return current.timerOwner() == null ? current : new LocalReplyState(null, current.handler());
			});
			if (!canAccept(previous, afterDeadline)) return;
			if (previous.timerOwner() != null && !previous.timerOwner().cancelLocalReply(this)) return;
			previous.handler().handle(reply);
		}

		private static boolean canAccept(LocalReplyState current, boolean afterDeadline) {
			// The owning event loop may not yet have been able to run the scheduled expiry.
			return current != null && (current.timerOwner() == null || !afterDeadline);
		}

		void expire(String topic, int timeout) {
			var waiting = state.get();
			if (waiting == null || waiting.timerOwner() == null || !state.compareAndSet(waiting, null)) return;
			if (waiting.timerOwner().cancelLocalReply(this)) {
				waiting.handler().handle(new EventBusMessage(new CommTimeoutException(timeout)).setTopic(topic));
			}
		}

		void discard() {
			state.set(null);
		}
	}

	private static String inheritTraceparent(EventBusMessage message) {
		String caller = TraceContext.current();
		if (caller != null && message.getTraceparent() == null) message.setTraceparent(caller);
		return caller;
	}

	// The same transport deadline covers both time in the queue and asynchronous target lookup.
	private record QueuedSend(EventBusMessage message, ComRequestWrapper pending) {}

	private static final class TopicQueue extends QueueList<EventBusMessage> {
		private final Map<String, ComRequestWrapper> waiting = new HashMap<>();

		TopicQueue(int capacity, QueueCapacityMode mode) {
			super(capacity, mode);
		}

		void enqueue(EventBusMessage message, Handler<EventBusMessage> callback,
				CommunicationSpi transport, int timeout) {
			String id = message.getId();
			String topic = message.getTopic();
			var pending = new ComRequestWrapper(id, topic, new Handler<>() {
				@Override
				public void handle(AbstractInteractMessage response) {
					complete(id, this);
					if (callback == null) return;
					if (response instanceof EventBusMessage reply) callback.handle(reply);
					else if (response instanceof TCPMessage failure) callback.handle(new EventBusMessage(failure).setTopic(topic));
				}
			}, timeout);

			// Detach the entire batch before calling user code. A callback can enqueue again.
			for (var dropped : admit(message, pending, transport)) {
				var failure = new EventBusMessage(new IllegalStateException("QUEUE_FULL"))
						.setTopic(dropped.getTopic()).setCode(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST_FAIL);
				failure.setId(dropped.getId());
				dropped.handle(failure);
			}
		}

		private synchronized List<ComRequestWrapper> admit(EventBusMessage message, ComRequestWrapper pending,
				CommunicationSpi transport) {
			List<ComRequestWrapper> dropped = List.of();
			if (size() >= capacity() && !isEmpty()) {
				// QueueList.offer reports acceptance, but does not return the entries it evicts.
				switch (getCapacityMode()) {
					case HOLD_EXISTING -> { return List.of(pending); }
					case ACCEPT_NEW -> {
						dropped = new ArrayList<>(1);
						detach(first(), transport, dropped);
					}
					case CLEAR_ALL -> {
						dropped = new ArrayList<>(size());
						for (var entry : this) detach(entry, transport, dropped);
					}
				}
			}
			if (!offer(message)) return List.of(pending);
			transport.addHandlerToRequestQueue(pending.getId(), pending);
			waiting.put(pending.getId(), pending);
			return dropped;
		}

		private void detach(EventBusMessage entry, CommunicationSpi transport, List<ComRequestWrapper> dropped) {
			var pending = waiting.remove(entry.getId());
			if (pending != null) {
				transport.cancelRequest(pending.getId());
				dropped.add(pending);
			}
		}

		private synchronized void complete(String id, Handler<AbstractInteractMessage> handler) {
			// A delayed completion must not remove another request that reused the same ID.
			var pending = waiting.get(id);
			if (pending != null && pending.getHandler() == handler) {
				waiting.remove(id);
				removeIf(message -> id.equals(message.getId()));
			}
		}

		synchronized QueuedSend nextLive() {
			EventBusMessage entry;
			while ((entry = poll()) != null) {
				var pending = waiting.get(entry.getId());
				if (pending != null && !pending.hasExpired()) return new QueuedSend(entry, pending);
				waiting.remove(entry.getId());
			}
			return null;
		}

		// Claim immediately before dispatch. Expiry after this point does not cancel in-flight work.
		synchronized boolean claim(QueuedSend send) {
			var pending = send.pending();
			return waiting.remove(pending.getId(), pending) && !pending.hasExpired();
		}
	}

	private boolean isSessionTopic(String topic) {
		return sessionValidation != null && sessionValidation.topic().equals(topic);
	}

	/** Check a resolved application validation address before registering or sending on it. */
	public boolean matchesSessionAddress(String topic) {
		return sessionValidation == null || isSessionTopic(topic);
	}

	private record SessionTarget(ClusterNode node, SessionRoute route) {}

	private SessionTarget sessionTarget(EventBusMessage request) {
		var cluster = getCluster();
		var discovery = cluster.getDiscoverySpi();
		if (discovery == null) return null;
		// Inspect one membership snapshot. A topic announcement is never a candidate identity.
		synchronized (discovery) {
			SessionTarget selected = null;
			for (var peer : cluster.getRemoteNodes()) {
				if (peer.nodeType() != NodeType.AuthApp) continue;
				var route = SessionRoute.bind(cluster, sessionValidation, request, peer, peer.getComSocket(), true);
				if (route == null) continue;
				if (selected != null) return null;
				selected = new SessionTarget(peer, route);
			}
			return selected;
		}
	}

	private void requestSession(EventBusMessage request, Handler<EventBusMessage> callback) {
		if (!clustered || resourcesClosed || context.nodeType() != NodeType.RestAPIApp || callback == null) {
			rejectSession(callback);
			return;
		}
		request.setCode(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST);
		var target = sessionTarget(request);
		if (target == null || resourcesClosed) {
			rejectSession(callback);
			return;
		}
		getCommunicationSpi().send(target.node(), request, getConfig().getTimeout(), reply -> {
			if (reply instanceof EventBusMessage result) callback.handle(result);
			else callback.handle(new EventBusMessage(reply.cause() == null
					? new IllegalStateException("Session validation unavailable") : reply.cause())
					.setTopic(sessionValidation.topic()));
		}, target.route());
	}

	private void rejectSession(Handler<EventBusMessage> callback) {
		if (callback != null) callback.handle(new EventBusMessage(new SecurityException("Session validation denied"))
				.setTopic(sessionValidation.topic()));
	}

	private void processMessageQueue(String topic, boolean start) {
		if (isSessionTopic(topic)) return;

		TopicQueue topicQueue = queue.get(topic);
		QueuedSend send = topicQueue == null ? null : topicQueue.nextLive();
		if (send != null) {

			if (start) {
				getContext().logger()
						.warn("Queued request detected -> [Topic=" + topic + ", QueueSize=" + queue.size() + "]");
			}

			findTargetNode(topic, targetNode -> {
				if (!topicQueue.claim(send)) {
					processMessageQueue(topic, false);
					return;
				}
				if (targetNode != null) {
					EventBusMessage entry = send.message();
					var write = getCommunicationSpi().send(targetNode,
							entry.setCode(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST), send.pending().getTimeout(), null);
					if (write == null) {
						processMessageQueue(topic, false);
						return;
					}
					write.addListener(hndlrSend -> {
						if (hndlrSend.isSuccess()) {
							getContext().logger().info("The queued message processed -> " + entry.getId());
						} else {
							getContext().logger().error(
									"An error occurred when the queued message processing -> " + entry.getId());
						}
						processMessageQueue(topic, false);
					});
				}

			});

		} else if (!start) {
			getContext().logger().info("Processing of queued requests finished -> [Topic=" + topic + "]");
		}
	}

	/**
	 * Sends a JSON object request, preferring a local consumer and enabling queuing when a
	 * cluster consumer is unavailable.
	 *
	 * @param topic destination address
	 * @param messageBody request payload
	 * @param responseHandler receives the reply or a failed message
	 */
	public void request(String topic, JsonObject messageBody, Handler<EventBusMessage> responseHandler) {
		EventBusMessage eventBusMessage = new EventBusMessage(messageBody.toBuffer());
		eventBusMessage.setTopic(topic);
		eventBusMessage.setNodeId(context.getId());
		request(eventBusMessage, true, true, responseHandler);
	}

	/**
	 * Sends a JSON array request, preferring a local consumer and enabling queuing when a
	 * cluster consumer is unavailable.
	 *
	 * @param topic destination address
	 * @param messageBody request payload
	 * @param responseHandler receives the reply or a failed message
	 */
	public void request(String topic, JsonArray messageBody, Handler<EventBusMessage> responseHandler) {
		EventBusMessage eventBusMessage = new EventBusMessage(messageBody.toBuffer());
		eventBusMessage.setTopic(topic);
		eventBusMessage.setNodeId(context.getId());
		request(eventBusMessage, true, true, responseHandler);
	}

	/**
	 * Sends a JSON object request with local preference and queuing disabled.
	 *
	 * @param topic destination address
	 * @param messageBody request payload
	 * @param responseHandler receives the reply or a failed message
	 */
	public void requestNoneQueue(String topic, JsonObject messageBody, Handler<EventBusMessage> responseHandler) {
		EventBusMessage eventBusMessage = new EventBusMessage(messageBody.toBuffer());
		eventBusMessage.setTopic(topic);
		eventBusMessage.setNodeId(context.getId());
		request(eventBusMessage, false, true, responseHandler);
	}

	/**
	 * Sends a buffer request, preferring a local consumer and enabling queuing when a
	 * cluster consumer is unavailable.
	 *
	 * @param topic destination address
	 * @param messageBody request payload
	 * @param responseHandler receives the reply or a failed message
	 */
	public void request(String topic, Buffer messageBody, Handler<EventBusMessage> responseHandler) {
		EventBusMessage eventBusMessage = new EventBusMessage(messageBody);
		eventBusMessage.setTopic(topic);
		eventBusMessage.setNodeId(context.getId());
		request(eventBusMessage, true, true, responseHandler);
	}

	/**
	 * Sends a buffer request with local preference and queuing disabled.
	 *
	 * @param topic destination address
	 * @param messageBody request payload
	 * @param responseHandler receives the reply or a failed message
	 */
	public void requestNoneQueue(String topic, Buffer messageBody, Handler<EventBusMessage> responseHandler) {
		EventBusMessage eventBusMessage = new EventBusMessage(messageBody);
		eventBusMessage.setTopic(topic);
		eventBusMessage.setNodeId(context.getId());
		request(eventBusMessage, false, true, responseHandler);
	}

	/**
	 * Sends a text request, preferring a local consumer and enabling queuing when a
	 * cluster consumer is unavailable.
	 *
	 * @param topic destination address
	 * @param messageBody request payload
	 * @param responseHandler receives the reply or a failed message
	 */
	public void request(String topic, String messageBody, Handler<EventBusMessage> responseHandler) {
		EventBusMessage eventBusMessage = new EventBusMessage(messageBody);
		eventBusMessage.setTopic(topic);
		eventBusMessage.setNodeId(context.getId());
		request(eventBusMessage, true, true, responseHandler);
	}

	/**
	 * Sets the request's source node ID and dispatches it with local preference and queuing enabled.
	 *
	 * @param eventBusMessage request carrying its destination topic
	 * @param responseHandler receives the reply or a failed message
	 */
	public void request(EventBusMessage eventBusMessage, Handler<EventBusMessage> responseHandler) {
		eventBusMessage.setNodeId(context.getId());
		request(eventBusMessage, true, true, responseHandler);
	}

	/**
	 * Sends a text request with local preference and queuing disabled.
	 *
	 * @param topic destination address
	 * @param messageBody request payload
	 * @param responseHandler receives the reply or a failed message
	 */
	public void requestNoneQueue(String topic, String messageBody, Handler<EventBusMessage> responseHandler) {
		EventBusMessage eventBusMessage = new EventBusMessage(messageBody);
		eventBusMessage.setTopic(topic);
		eventBusMessage.setNodeId(context.getId());
		request(eventBusMessage, false, true, responseHandler);
	}

	/**
	 * To find possible consumer on remote nodes
	 * 
	 * @param topic
	 * @param handler
	 */ 
	private void findTargetNode(String topic, Handler<ClusterNode> handler) {

		if (getCluster().getDiscoverySpi().getConfig().getDiscoveryType() == DiscoveryType.HTTP) {

			TCPMessage message = new TCPMessage().setCode(TcpMessageCode.TCP_COM_EVENT_BUS_SELECT_CONSUMER_NODE)
					.setPayload(Buffer.buffer(topic));

			Optional<ClusterNode> discNode = getCluster().getAllNodes().stream()
					.filter(p -> p.getAttributes().containsKey("isHttpDiscoveryServer")
							&& (Boolean) p.getAttributes().get("isHttpDiscoveryServer") == true)
					.findFirst();
			AtomicBoolean completed = new AtomicBoolean(false);
			AtomicBoolean fallbackStarted = new AtomicBoolean(false);

			Handler<ClusterNode> completeOnce = targetNode -> {
				if (completed.compareAndSet(false, true)) {
					handler.handle(targetNode);
				}
			};

			// Fallback: if discovery server is not reachable (down / no com socket / request fails),
			// try the non-HTTP explore mechanism to keep the system functional.
			// Runs at most once per lookup: both the fallback timer and the
			// discovery callback may trigger it.
			Handler<Void> fallbackExplore = v -> {
				if (completed.get() || !fallbackStarted.compareAndSet(false, true)) {
					return;
				}
				List<ClusterNode> targets = new ArrayList<ClusterNode>();
				List<ClusterNode> nodes = Nodes.getRemoteNodes(context);

				Future[] consumerExplore = new Future[nodes.size()];

				for (int i = 0; i < nodes.size(); i++) {
					consumerExplore[i] = exploreRemoteConsumer(nodes.get(i), topic).onSuccess(h -> {
						if (h != null) {
							targets.add(h);
						}
					});
				}

				Futures.join(consumerExplore).onFailure(f -> {
					f.printStackTrace();
				}).onComplete(c -> {
					Handler<EventBusMessage> hasLocalConsumer = localConsumers.getByTopic(topic);

					if (hasLocalConsumer != null) {
						targets.add(getContext());
					}

					ClusterNode targetNode = targets.size() > 0 ? targets.get(random.nextInt(targets.size())) : null;
					completeOnce.handle(targetNode);
				});
			};

			if (discNode.isPresent()) {
				long fallbackTimer = getContext().timer(v -> fallbackExplore.handle(null), HTTP_DISCOVERY_FALLBACK_DELAY_MS);

				getCommunicationSpi().send(discNode.get(), message, getConfig().getExploreTimeout(), hndlrExp -> {
					if (completed.get()) {
						return;
					}
					if (hndlrExp.succeeded()) {

						TCPMessage response = hndlrExp.deserializePayload();
						if (response.getPayload() != null) {
							ClusterNode node = getCluster().getNodeById(response.getPayload().toString());
							if (completed.compareAndSet(false, true)) {
								getContext().cancel(fallbackTimer);
								handler.handle(node);
							}
						} else {
							// Discovery reachable but has no record; still fallback to explore.
							getContext().cancel(fallbackTimer);
							fallbackExplore.handle(null);
						}

					} else {
						getContext().cancel(fallbackTimer);
						fallbackExplore.handle(null);
					}
				});
			} else {
				fallbackExplore.handle(null);
			}

		} else {
			
			List<ClusterNode> targets = new ArrayList<ClusterNode>();
			List<ClusterNode> nodes = Nodes.getRemoteNodes(context);

			Future[] consumerExplore = new Future[nodes.size()];
			
			for (int i = 0; i < nodes.size(); i++) {
				consumerExplore[i] = exploreRemoteConsumer(nodes.get(i), topic).onSuccess(h -> {
					if (h != null) {
						targets.add(h);
					}
				});
			}

			Futures.join(consumerExplore).onFailure(f -> {
				f.printStackTrace();
			}).onComplete(c -> {
				Handler<EventBusMessage> hasLocalConsumer = localConsumers.getByTopic(topic);

				if (hasLocalConsumer != null) {
					targets.add(getContext());
				}

				// TODO eventbus load balancing RoundRobin
				ClusterNode targetNode = targets.size() > 0 ? targets.get(random.nextInt(targets.size())) : null;
				handler.handle(targetNode);
			});
		}

	}

	/**
	 * Asks a cluster node whether it serves the topic, using the configuration's exploration timeout.
	 *
	 * @param node remote node to query
	 * @param topic address to look up
	 * @return future for the queried node if it has a consumer, {@code null} if it does not, or the transport or decoding failure
	 */
	public Future<ClusterNode> exploreRemoteConsumer(ClusterNode node, String topic) {

		Promise<ClusterNode> promise = Promise.promise();
		TCPMessage message = new TCPMessage().setCode(TcpMessageCode.TCP_COM_EVENT_BUS_EXPLORE_CONSUMER)
				.setPayload(Buffer.buffer(topic));
		// Explore must be bounded well below the request timeout: Futures.join in
		// findTargetNode waits for ALL nodes, so one stale node would otherwise
		// delay every request by the full response timeout.
		getCommunicationSpi().send(node, message, getConfig().getExploreTimeout(), hndlrExp -> {
			if (hndlrExp.succeeded()) {
				try {
					if (hndlrExp.<Boolean>deserializePayload()) {
						promise.tryComplete(node);
					} else {
						promise.tryComplete(null);
					}
				} catch (Exception e) {
					e.printStackTrace();
					promise.tryFail(e);
				}

			} else {
				promise.tryFail(hndlrExp.cause());
			}
		});
		return promise;

	}

	@Override
	public Context getContext() {
		return this.context;
	}

	/**
	 * Returns the mutable settings used for subsequent routing.
	 *
	 * @return bus configuration
	 */
	public EventBusConfig getConfig() {
		return config;
	}

	/**
	 * Replaces the settings reference used for subsequent operations. The session
	 * validation policy must match the policy selected at construction.
	 *
	 * @param config non-null bus settings
	 * @throws IllegalArgumentException if the replacement changes the session validation policy
	 */
	public void setConfig(EventBusConfig config) {
		if (config != null) config.bindSessionPolicy(sessionValidation);
		else if (sessionValidation != null) throw new IllegalArgumentException("Session validation settings required");
		this.config = config;
	}

	/**
	 * Returns the security component associated with this bus.
	 *
	 * @return configured component
	 */
	public EventBusSecurity getEventBusSecurity() {
		return eventBusSecurity;
	}

	/**
	 * Installs a replacement security component.
	 *
	 * @param eventBusSecurity replacement component
	 */
	public void setEventBusSecurity(EventBusSecurity eventBusSecurity) {
		this.eventBusSecurity = eventBusSecurity;
	}

	/**
	 * Looks up the live waiting request queue for a topic.
	 *
	 * @param topic address to look up
	 * @return queue, or {@code null} until one is created
	 */
	public QueueList<EventBusMessage> getQueue(String topic) {
		return queue.get(topic);
	}

	/**
	 * Returns the registry of local topic registrations.
	 *
	 * @return live consumer registry
	 */
	public Consumers getLocalConsumers() {
		return localConsumers;
	}

	/**
	 * Re-register local consumer topics on the active HTTP discovery server.
	 * 
	 * Rationale: discovery keeps an in-memory consumer registry. After discovery-server
	 * restart, nodes will reconnect but the registry will be empty unless consumers are
	 * re-registered.
	 */
	public void reRegisterLocalConsumersOnDiscovery() {
		if (!initialized || !clustered || getCluster() == null) {
			return;
		}
		try {
			if (getCluster().getDiscoverySpi() == null
					|| getCluster().getDiscoverySpi().getConfig() == null
					|| getCluster().getDiscoverySpi().getConfig().getDiscoveryType() != DiscoveryType.HTTP) {
				return;
			}

			// Find discovery server node by attribute
			Optional<ClusterNode> discNode = getCluster().getAllNodes().stream()
					.filter(p -> p.getAttributes() != null && p.getAttributes().containsKey("isHttpDiscoveryServer")
							&& (Boolean) p.getAttributes().get("isHttpDiscoveryServer") == true)
					.findFirst();
			if (discNode.isEmpty()) {
				return;
			}

			String nodeId = getContext().id();
			// Consumers map key is Consumer (contains topic/nodeId), value is handler.
			for (var e : localConsumers.entrySet()) {
				synchronized (localConsumers) {
					try {
						Consumer c = e.getKey();
						if (c == null || c.getTopic() == null || !localConsumers.containsKey(c) || isGatewayRouteInspection(c.getTopic())) {
							continue;
						}
						var msg = consumerRegistryMessage(TcpMessageCode.TCP_COM_EVENT_BUS_REGISTER_CONSUMER, c.getTopic())
								.setNodeId(nodeId);
						getCommunicationSpi().send(discNode.get(), msg, null);
					} catch (Exception ignore) {
					}
				}
			}
		} catch (Exception ignore) {
		}
	}

}
