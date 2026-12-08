package com.approok.web.app;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.Semaphore;

import com.approok.core.app.WiApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.eventbus.EventBus.ConsumerRegistration;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.type.NodeType;
import com.approok.web.GatewaySpi;
import com.approok.web.config.GatewayConfig;
import com.approok.web.http.HttpEndpoint;
import com.approok.web.http.HttpEndpointHealth.Admission;
import com.approok.web.http.HttpProxyRequestHandler;
import com.approok.web.http.HttpProxyRootException;
import com.approok.web.http.HttpProxyServer;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpProxyRoutingException;
import com.approok.web.http.client.HttpProxyClientPool;
import com.approok.web.http.route.GatewayMaintenanceObservation;
import com.approok.web.http.route.GatewayRouteTable;
import com.approok.web.http.route.HttpRouteMatcher;

import io.netty.channel.Channel;
import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * HTTP gateway application that discovers routable service endpoints and forwards
 * requests according to the configured gateway policy.
 */
public class GatewayApplication extends AbstractWebApplication {

	private static final long serialVersionUID = 3852606135949640674L;
	/** Gateway spi. */
	private GatewaySpi gatewaySpi;
	/** Gateway configuration. */
	private GatewayConfig gatewayConfig;
    /** Route table. */
    private final GatewayRouteTable routeTable =
            new GatewayRouteTable(() -> cluster() == null ? Map.of() : cluster().getNodes());
    /** Route discovery. */
    private GatewayRouteDiscovery routeDiscovery;
    private ConsumerRegistration routeInspection;
    private final Semaphore routeInspectionRequests = new Semaphore(2);

    /** {@return the route table} */
    public GatewayRouteTable getRouteTable() { return routeTable; }

    @Override protected synchronized void beforeHttpServerStop() {
        if (routeInspection != null) { routeInspection.close(); routeInspection = null; }
        if (routeDiscovery != null) { routeDiscovery.close(); routeDiscovery = null; }
    }

	/**
	 * Creates a gateway application with the supplied name and runtime configuration.
	 *
	 * @param name name for this operation
	 * @param config runtime configuration for this operation
	 */
	public GatewayApplication(String name, AppRookConfig config) {
		this(name, AppRookConfig.toLegacy(config));
	}

	/**
	 * Creates the application with legacy runtime settings.
	 *
	 * @param name application name
	 * @param wiLabsConfig runtime settings
	 * @deprecated use {@link #GatewayApplication(String, AppRookConfig)}
	 */
	@Deprecated
	public GatewayApplication(String name, WiLabsConfig wiLabsConfig) {
		super(name, wiLabsConfig);
	}

	@Override
	public <T extends WiApplication> WiApplication initEndPoint(Handler<AsyncResult<T>> handler) {
		try {
			logger().info(getName() + " HttpServer initializing..");
			Objects.requireNonNull(getEndPointConfig(),
					"End Point Configuration must be set for the RestAPI Application");
			initProxyServer(handler);
		} catch (Exception e) {
            handler.handle(Future.failedFuture(e));
		}
		return this;
	}

	@SuppressWarnings("unchecked")
	private synchronized <T> void initProxyServer(Handler<AsyncResult<T>> handler) {
		try {
			if (getGatewaySpi() == null) {

				setGatewaySpi(new GatewaySpi() {

					@Override
					public void forwarded(String fwId, HttpRequest request, Channel ctx, JsonObject info) {
					}

					@Override
					public void caughtException(String fwId, HttpRequest request, Channel ctx,
							List<Entry<String, ClusterNode>> nodes, ClusterNode selectedNode, Throwable cause) {
						GatewayApplication.this.caughtException(fwId, request, ctx, nodes, selectedNode, cause);
					}

					@Override
					public void candidateNodesFound(String fwId, HttpRequest request, Channel ctx,
							List<Entry<String, ClusterNode>> nodes, Handler<AsyncResult<ClusterNode>> handler) {
						selectTargetNode(fwId, request, ctx, nodes, handler);

					}
				});

			}

			beforeHttpServerStop();
            webServer = new HttpProxyServer(this, getEndPointConfig());
            HttpProxyServer listeningServer = webServer();
            listeningServer.onClose(ignored -> {
                synchronized (this) { if (webServer == listeningServer) beforeHttpServerStop(); }
            });
            if (cluster() != null && cluster().getCommunicationSpi() != null) {
                routeDiscovery = new GatewayRouteDiscovery(this, routeTable);
                routeDiscovery.start();
            }
            if (eventBus() != null) {
                routeInspection = eventBus().registerGatewayRouteInspection(request -> inspectRoutes(listeningServer, request));
            }
			webServer().requestHandler(this.mProxyHandler);
			webServer().listen(ar1 -> {
				if (ar1.succeeded()) {
					logger().info(getName() + " HttpServer successfully deployed -> "
							+ (getEndPointConfig().isSsl() ? "https://" : "http://") + getEndPointConfig().getHost()
							+ ":" + getEndPointConfig().getPort() + getEndPointConfig().getRootPath() + "/");
					handler.handle(Future.succeededFuture((T) this));
				} else {
                    beforeHttpServerStop();
					handler.handle(Future.failedFuture(ar1.cause()));
				}
			});
		} catch (Exception e) {
            beforeHttpServerStop();
			handler.handle(Future.failedFuture(e));
		}
	}

    private void inspectRoutes(HttpProxyServer server, EventBusMessage request) {
        if (!routeInspectionRequests.tryAcquire()) {
            request.replyFail("Gateway route observation busy");
            return;
        }
        try {
            runOnWorker(ignored -> {
                try {
                    JsonObject query;
                    Buffer payload = request.getPayload();
                    try {
                        if (payload == null || payload.length() > 1024) {
                            throw new IllegalArgumentException("Invalid Gateway inspection request");
                        }
                        query = new JsonObject(payload.toString());
                    } finally {
                        if (payload != null) payload.release();
                    }
                    String selected = query.getString("nodeId");
                    if (selected == null || selected.isBlank() || selected.length() > 128) {
                        throw new IllegalArgumentException("Invalid selected node");
                    }
                    var client = server.getProxyClient();
                    boolean listening = server == webServer() && server.isAcceptingTraffic() && client != null;
                    var snapshot = routeTable.maintenanceObservation(id(), selected,
                            selected.equals(id()) || Boolean.TRUE.equals(query.getBoolean("selectedIsGateway")),
                            Boolean.TRUE.equals(query.getBoolean("endpointExpected")), listening,
                            client == null ? endpoint -> Admission.BLOCKED : client.health()::admission);
                    Buffer response = Json.encodeToBuffer(snapshot);
                    try {
                        if (response.length() > GatewayMaintenanceObservation.MAX_REPORT_BYTES) {
                            throw new IllegalArgumentException("Gateway inspection response exceeds its size limit");
                        }
                        request.replySuccess(response);
                    } finally { response.release(); }
                } catch (Exception failure) {
                    if (!request.isTerminated()) request.replyFail("Gateway route observation unavailable");
                } finally {
                    routeInspectionRequests.release();
                }
            });
        } catch (RuntimeException rejected) {
            routeInspectionRequests.release();
            if (!request.isTerminated()) request.replyFail("Gateway route observation unavailable");
        }
    }

	/** Proxy handler. */
	HttpProxyRequestHandler mProxyHandler = new HttpProxyRequestHandler() {

		@Override
		public void handler(HttpRequest request, Channel ctx, Handler<AsyncResult<HttpEndpoint>> handler) {
			route(request, ctx, null, handler);
		}

		@Override
		public void handler(HttpRequest request, Channel ctx,
				Set<HttpEndpoint> excludedEndpoints,
				Handler<AsyncResult<HttpEndpoint>> handler) {
			route(request, ctx, excludedEndpoints, handler);
		}

		/**
		 * Core routing logic shared by both handler() overloads.
		 *
		 * @param excludedEndpoints endpoints to skip during node selection (may be null)
		 */
        private void route(HttpRequest request, Channel ctx,
                Set<HttpEndpoint> excludedEndpoints, Handler<AsyncResult<HttpEndpoint>> handler) {
            String fwId = UUID.randomUUID().toString();
            AtomicBoolean answered = new AtomicBoolean();
            Handler<AsyncResult<HttpEndpoint>> complete = result -> {
                if (answered.compareAndSet(false, true)) handler.handle(result);
            };
            try {
                String path = HttpRouteMatcher.path(request.uri());
                if (path.equals("/")) {
                    complete.handle(Future.failedFuture(new HttpProxyRootException("This is Gateway Service -> " + getName())));
                    return;
                }
                List<GatewayRouteTable.Candidate> candidates;
                try {
                    candidates = healthyCandidates(request, excludedEndpoints);
                } catch (HttpProxyRoutingException unavailable) {
                    if (getGatewaySpi() == null) complete.handle(Future.failedFuture(unavailable));
                    else getGatewaySpi().noCandidateNodeFound(fwId, request, ctx, result -> {
                        if (result.succeeded() && Boolean.FALSE.equals(result.result()) && ctx != null) ctx.close();
                        complete.handle(Future.failedFuture(result.failed() ? result.cause() : unavailable));
                    });
                    return;
                }
                List<Entry<String, ClusterNode>> nodes = candidates.stream()
                        .<Entry<String, ClusterNode>>map(c -> Map.entry(c.node().id(), c.node())).toList();
                AtomicBoolean selectionAnswered = new AtomicBoolean();
                Handler<AsyncResult<ClusterNode>> selected = result -> {
                    if (!selectionAnswered.compareAndSet(false, true) || answered.get()) return;
                    try {
                        if (result.failed()) {
                            complete.handle(Future.failedFuture(result.cause()));
                            if (getGatewaySpi() != null) getGatewaySpi().caughtException(fwId, request, ctx, nodes, null, result.cause());
                            return;
                        }
                        ClusterNode node = result.result() == null ? selectNode(nodes) : result.result();
                        // An SPI can only choose from eligible nodes, including after an asynchronous callback.
                        if (node == null || candidates.stream().noneMatch(c -> c.node() == node))
                            throw new HttpProxyRoutingException(HttpResponseStatus.SERVICE_UNAVAILABLE);
                        var current = healthyCandidates(request, excludedEndpoints).stream()
                                .filter(c -> c.node() == node).findFirst()
                                .orElseThrow(() -> new HttpProxyRoutingException(HttpResponseStatus.SERVICE_UNAVAILABLE));
                        if (request.isProxyManaged() && !request.attachRouteReservation(
                                routeTable.reserve(current, request.method().name(), request.uri())))
                            throw new HttpProxyRoutingException(HttpResponseStatus.SERVICE_UNAVAILABLE);
                        complete.handle(Future.succeededFuture(current.endpoint().forNode(node.id())));
                        if (getGatewaySpi() != null) {
                            JsonObject info = new JsonObject().put("candidateCount", nodes.size()).put("selectedNodeId", node.id())
                                    .put("selectedTargetHost", current.endpoint().getHost()).put("selectedTargetPort", current.endpoint().getPort())
                                    .put("targetURI", request.uri());
                            getGatewaySpi().forwarded(fwId, request, ctx, info);
                        }
                    } catch (Exception failure) { complete.handle(Future.failedFuture(failure)); }
                };
                if (getGatewaySpi() == null) selected.handle(Future.succeededFuture(selectNode(nodes)));
                else getGatewaySpi().candidateNodesFound(fwId, request, ctx, nodes, selected);
            } catch (IllegalArgumentException invalidPath) {
                complete.handle(Future.failedFuture(new HttpProxyRoutingException(HttpResponseStatus.BAD_REQUEST)));
            } catch (Exception failure) { complete.handle(Future.failedFuture(failure)); }
        }

	};

    private List<GatewayRouteTable.Candidate> healthyCandidates(HttpRequest request, Set<HttpEndpoint> excluded) {
        List<GatewayRouteTable.Candidate> candidates = routeTable.candidates(request.method().name(), request.uri(), excluded);
        HttpProxyServer server = webServer();
        if (server != null && server.getProxyClient() != null) {
            candidates = candidates.stream().filter(c -> server.getProxyClient().health().isAvailable(c.endpoint())).toList();
            if (candidates.isEmpty()) throw new HttpProxyRoutingException(HttpResponseStatus.SERVICE_UNAVAILABLE);
        }
        return candidates;
    }

	/**
	 * Selects a target from the eligible gateway routes and reports the decision.
	 *
	 * @param fwId forwarding identifier used for target selection
	 * @param request incoming proxy request
	 * @param ctx channel context for the request
	 * @param nodes eligible candidate nodes
	 * @param handler callback for the selection result
	 */
	public void selectTargetNode(String fwId, HttpRequest request, Channel ctx, List<Entry<String, ClusterNode>> nodes,
			Handler<AsyncResult<ClusterNode>> handler) {
		handler.handle(Future.succeededFuture(selectNode(nodes)));
	}

	/**
	 * Selects a target node using the configured built-in policy (random by default).
	 * Only active nodes (with an established and active comSocket) are considered.
	 * If no active node is available, returns null — callers must handle null
	 * and fail the request rather than forwarding to a known-dead node.
	 *
	 * <p>Previously this fell back to the full node list when no active node was
	 * found. That caused "Address already in use" errors under load: a node whose
	 * comSocket was not yet ready would be selected, the upstream TCP connect would
	 * fail, and every failure burned an ephemeral port via TIME_WAIT.</p>
	 *
	 * @param nodes nodes for this operation
	 * @return the select node result
	 */
	public ClusterNode selectNode(List<Entry<String, ClusterNode>> nodes) {
		List<Entry<String, ClusterNode>> activeNodes = nodes.stream()
				.filter(p -> {
                    var connection = p.getValue().getComSocket();
                    return connection != null && connection.isActive();
                })
				.toList();

		if (activeNodes.isEmpty()) {
			// No node with an active comSocket — return null so the caller can
			// send a proper 503 instead of attempting a doomed TCP connect.
			return null;
		}
        if (activeNodes.size() > 1 && gatewayConfig != null
                && gatewayConfig.getLoadBalancingPolicy() == GatewayConfig.LoadBalancingPolicy.LEAST_LOADED_OF_TWO) {
            var server = webServer();
            var pool = server == null ? null : server.getProxyClient();
            if (pool != null) {
                var choice = selectLessLoaded(activeNodes, pool);
                if (choice != null) return choice;
            }
        }
        return activeNodes.get(ThreadLocalRandom.current().nextInt(activeNodes.size())).getValue();
    }

    private ClusterNode selectLessLoaded(List<Entry<String, ClusterNode>> nodes, HttpProxyClientPool pool) {
        var destinations = new LinkedHashMap<HttpEndpoint, ClusterNode>();
        for (var entry : nodes) {
            HttpEndpoint endpoint = routeTable.endpoint(entry.getValue().id());
            if (endpoint != null) destinations.putIfAbsent(endpoint, entry.getValue());
        }
        var choices = List.copyOf(destinations.entrySet());
        if (choices.isEmpty()) return null;
        if (choices.size() == 1) return choices.getFirst().getValue();

        var random = ThreadLocalRandom.current();
        int first = random.nextInt(choices.size());
        int second = random.nextInt(choices.size() - 1);
        var firstChoice = choices.get(first);
        var secondChoice = choices.get(second >= first ? second + 1 : second);
        return pool.activeRequests(firstChoice.getKey()) <= pool.activeRequests(secondChoice.getKey())
                ? firstChoice.getValue() : secondChoice.getValue();
    }

    private void caughtException(String fwId, HttpRequest request, Channel ctx, List<Entry<String, ClusterNode>> nodes,
            ClusterNode selectedNode, Throwable cause) {
        logger().error(cause);
    }

	/** {@return the gateway spi} */
	public GatewaySpi getGatewaySpi() {
		return gatewaySpi;
	}

	/**
	 * Sets the gateway spi.
	 *
	 * @param gatewaySpi new gateway spi
	 */
	public void setGatewaySpi(GatewaySpi gatewaySpi) {
		this.gatewaySpi = gatewaySpi;
	}

	@Override
	public HttpProxyServer webServer() {
		return (HttpProxyServer) super.webServer();
	}

	@Override
	public NodeType nodeType() {
		return NodeType.GatewayApp;
	}

	/** {@return the gateway configuration} */
	public GatewayConfig getGatewayConfig() {
		return gatewayConfig;
	}

	/**
	 * Sets the gateway configuration.
	 *
	 * @param gatewayConfig new gateway configuration
	 */
	public void setGatewayConfig(GatewayConfig gatewayConfig) {
		this.gatewayConfig = gatewayConfig;
	}

}
