package com.approok.web.app;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.tls.JksConfig;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.PfxConfig;
import com.approok.core.tls.SSLEngineConfig;
import com.approok.core.socket.AbstractServer;
import com.approok.core.type.NodeType;
import com.approok.core.utils.Util;
import com.approok.core.utils.UtilNetwork;
import com.approok.core.utils.AppRookUUID;
import com.approok.security.BasicAuthProvider;
import com.approok.web.AbstractController;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpProxyServer;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpServer;
import com.approok.web.http.route.HttpRouter;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.ssl.ClientAuth;
import io.netty.handler.ssl.OpenSsl;

/**
 * Base application for HTTP endpoints, with application-owned provider settings and
 * server lifecycle integration.
 */
public abstract class AbstractWebApplication extends EventBusApplication {

	private static final long serialVersionUID = 7347087774089813736L;

	/** Web server. */
	protected volatile AbstractServer<HttpMessageSocket<HttpRequest>> webServer;

	/** Router. */
	protected HttpRouter router;
	/** Endpoint configuration. */
	private HttpServerConfig endPointConfig;
	/** Controllers. */
	private List<AbstractController> controllers;

	/** Basic auth provider. */
	private BasicAuthProvider basicAuthProvider;

	/**
	 * Creates a web application with the supplied name and runtime configuration.
	 *
	 * @param name name for this operation
	 * @param config runtime configuration for this operation
	 */
	public AbstractWebApplication(String name, AppRookConfig config) {
		this(name, AppRookConfig.toLegacy(config));
	}

	/**
	 * Creates the application with legacy runtime settings.
	 *
	 * @param name application name
	 * @param wiLabsConfig runtime settings
	 * @deprecated use {@link #AbstractWebApplication(String, AppRookConfig)}
	 */
	@Deprecated
	public AbstractWebApplication(String name, WiLabsConfig wiLabsConfig) {
		super(name, wiLabsConfig);
	}

	@Override
	public void initAttributes(Map<String, Object> attributes) {
		try {
			attributes.put("hasHttpEndPoint", getEndPointConfig() != null);
			if (getEndPointConfig() != null) {
				JsonObject endPointConfiguration = new JsonObject();
				endPointConfiguration.put("rootPath", getEndPointConfig().getRootPath());

				if (getEndPointConfig().getHost().contains("/")) {
					InetAddress host = UtilNetwork.availableIpAddressFromSubnet(getEndPointConfig().getHost());
					endPointConfiguration.put("host", host.getHostAddress());
					endPointConfiguration.put("subnet", getEndPointConfig().getHost());
				} else {
					endPointConfiguration.put("host", getEndPointConfig().getHost());
				}

				endPointConfiguration.put("port", getEndPointConfig().getPort());
				endPointConfiguration.put("ssl", getEndPointConfig().isSsl());
				attributes.put("endPointConfiguration", endPointConfiguration.encode());

				// Pre-set the parsed field on the local ClusterNode (this Context instance)
				// so getParsedEndPointConfig() works consistently for local and remote nodes.
				setParsedEndPointConfig(endPointConfiguration);

				if (getEndPointConfig().isSsl()) {
					initializeSslConfig(getEndPointConfig().getSslConfiguration());
				}
			}
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	@Override
	public <T extends WiApplication> void deploy(Handler<AsyncResult<T>> handler) {
	
		super.deploy(deployHandler -> {
			if (deployHandler.failed()) {
				handler.handle(Future.failedFuture(deployHandler.cause()));
				return;
			}
			var endpointResult = closeHistoryOnFailedDeploy(handler);
			try {
				runOnContext(ar -> {
					try {
						if (getBasicAuthProvider() == null) {
							setBasicAuthProvider(new BasicAuthProvider());
							getBasicAuthProvider().setContext(this);
						}
						initEndPoint(endpointResult);
					} catch (Exception failure) {
						endpointResult.handle(Future.failedFuture(failure));
					}
				});
			} catch (RuntimeException failure) {
				endpointResult.handle(Future.failedFuture(failure));
			}
		});
	}

	private <T> boolean initializeSslConfig(SslConfig sslConfiguration) {

		// initialize Ssl configuration
		KeyStoreConfig keyStoreOptions = null;
		KeyStoreConfig trustKeyStoreOptions = null;
		String keyStorePassword = sslConfiguration.getKeyStorePassword() == null
				? sslConfiguration.getTrustStorePassword() : sslConfiguration.getKeyStorePassword();

		if (sslConfiguration.getKeyStoreType().equalsIgnoreCase("JKS")) {
			keyStoreOptions = new JksConfig().setKeySotoreFile(sslConfiguration.getKeyStoreFilePath())
					.setPassword(keyStorePassword);
		}

		if (sslConfiguration.getKeyStoreType().startsWith("PKCS12")) {
			keyStoreOptions = new PfxConfig().setKeySotoreFile(sslConfiguration.getKeyStoreFilePath())
					.setPassword(keyStorePassword);
		}

		if (sslConfiguration.getTrustStoreFilePath() != null && sslConfiguration.getTrustStoreType().equalsIgnoreCase("JKS")) {
			trustKeyStoreOptions = new JksConfig().setKeySotoreFile(sslConfiguration.getTrustStoreFilePath())
					.setPassword(sslConfiguration.getTrustStorePassword());
		}

		if (sslConfiguration.getTrustStoreFilePath() != null && sslConfiguration.getTrustStoreType().equalsIgnoreCase("PKCS12")) {
			trustKeyStoreOptions = new PfxConfig().setKeySotoreFile(sslConfiguration.getTrustStoreFilePath())
					.setPassword(sslConfiguration.getTrustStorePassword());
		}

		getEndPointConfig().setKeyStoreConfig(keyStoreOptions);
		getEndPointConfig().setClientAuth(ClientAuth.NONE);
		getEndPointConfig().setTrustStoreConfig(trustKeyStoreOptions);

		if (sslConfiguration.getSslEngine().equalsIgnoreCase("OpenSSL")) {

			if (OpenSsl.isAvailable()) {

				getEndPointConfig().setSslEngineConfig(SSLEngineConfig.OPENSSL_ENGINE_CONFIG);
				getEndPointConfig().setSslEngineConfig(SSLEngineConfig.OPENSSL_ENGINE_CONFIG);

				getEndPointConfig().setSslEngineConfig(SSLEngineConfig.OPENSSL_ENGINE_CONFIG);
				getEndPointConfig().setSslEngineConfig(SSLEngineConfig.OPENSSL_ENGINE_CONFIG);
			} else {
				logger().warn("Ssl Engine is set as OpenSSL but The OpenSsl is not available ");
			}

		}
		return false;

	}

	@Override
	public void stopApplication(Handler<AsyncResult<Void>> handler) {
		stopHttpServer(stopped -> {
            if (stopped.failed()) handler.handle(Future.failedFuture(stopped.cause()));
            else { afterHttpServerStop(); super.stopApplication(handler); }
        });
	}

	private void stopHttpServer(Handler<AsyncResult<Void>> handler) {
		try {
            if (webServer instanceof com.approok.web.http.HttpServer server) server.stopGracefully().onComplete(handler);
            else {
                beforeHttpServerStop();
                if (webServer != null) webServer.stop();
                handler.handle(Future.succeededFuture());
            }
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}

	}

	/** Runs the hook that prepares the endpoint for an orderly HTTP shutdown. */
	protected void beforeHttpServerStop() {}
    /** Runs the hook after the HTTP server stops. */
    protected void afterHttpServerStop() {}

	@Override
	public void runConfiguration(JsonObject config, Handler<AsyncResult<Boolean>> handler) {

		super.runConfiguration(config, handlerRunConfig -> {

			if (handlerRunConfig.succeeded()) {

				try {
					boolean endPointConfigChanged = false;
					if (config.containsKey("endPointConfiguration")) {
						endPointConfigChanged = !config.getJsonObject("endPointConfiguration")
								.equals(new JsonObject(Json.encode(getEndPointConfig())));

					}

					if (handlerRunConfig.result() || endPointConfigChanged) {

                        HttpServerConfig nextConfig = endPointConfigChanged ? Json.decodeValue(
                                config.getJsonObject("endPointConfiguration").toString(), HttpServerConfig.class) : getEndPointConfig();
						stopHttpServer(stopHandler -> {
                            if (stopHandler.failed()) { handler.handle(Future.failedFuture(stopHandler.cause())); return; }
                            setEndPointConfig(nextConfig);
							initEndPoint(handlerInitendPoint -> {

								if (handlerInitendPoint.succeeded()) {
									handler.handle(Future.succeededFuture(true));
								} else {
									handler.handle(Future.failedFuture(handlerInitendPoint.cause()));
								}

							});
						});

					} else {
						handler.handle(Future.succeededFuture(false));
					}

				} catch (Exception e) {
					handler.handle(Future.failedFuture(e));
				}
			} else {
				handler.handle(Future.failedFuture(handlerRunConfig.cause()));
			}

		});

	}

	/**
	 * Starts the HTTP endpoint for this application.
	 *
	 * @param <T> type of the value handled by this API
	 * @param handler callback receiving the running application or a reported startup failure
	 * @return application that owns the endpoint
	 */
	public abstract <T extends WiApplication> WiApplication initEndPoint(Handler<AsyncResult<T>> handler);

	/**
	 * Registers the configured static-file mappings on the supplied router.
	 *
	 * @param router router that owns the mappings
	 * @param httpPaths configured HTTP path mappings
	 */
	public void initHttpPaths(HttpRouter router, Map<String, String> httpPaths) {
		try {
			for (String root : httpPaths.keySet()) {
				router.routeFile(AppRookUUID.timeBasedUUID().toString(), root, Paths.get(httpPaths.get(root)));
				logger().info("Static File Handler initialized for -> " + root + "/" + httpPaths.get(root));
			}

		} catch (Exception e) {
			throw e;
		}
	}

	/**
	 * To add a RestAPI Controller which is the type of {@link AbstractController}
	 * for Routing web API
	 * <p>
	 * The controller must have {@link Service} Annotation
	 *
	 * @param controller RestAPI Controller for routing {@link AbstractController}
	 * @return BaseMicroservice for continuous build
	 */
	public WiApplication addRestController(AbstractController controller) {

		try {
			if (!Util.checkClassAnnotation(controller.getClass(), Service.class)) {
				return this;
			}

		} catch (Exception e) {
			e.printStackTrace();
		}

		if (controller.application() == null) {
			controller.setWiApplication(this);
		}

		Annotation annotationService = Arrays.asList(controller.getClass().getAnnotations()).stream()
				.filter(p -> p.annotationType().getName().equals(Service.class.getName())).collect(Collectors.toList())
				.get(0);

		String controllerPrePath = ((Service) annotationService).rootPath().length() > 0
				? ((Service) annotationService).rootPath() + "/"
				: "/";

		List<Method> methods = Arrays.asList(controller.getClass().getMethods()).stream()
				.filter(new java.util.function.Predicate<Method>() { 
					@Override
					public boolean test(Method method) {
						return Arrays.asList(method.getAnnotations()).stream()
								.anyMatch(new java.util.function.Predicate<Annotation>() {

									@Override
									public boolean test(Annotation t) {
										return t.annotationType().getName().equals(ServiceMethod.class.getName());
									}
								});
					}
				}).collect(Collectors.toList());

		methods.forEach(method -> {
			for (Annotation annotation : method.getAnnotations()) {
				if (annotation.annotationType() == ServiceMethod.class) {
					ServiceMethod serviceMethod = ((ServiceMethod) annotation);

					router.route(HttpMethod.valueOf(serviceMethod.method().value),
							controllerPrePath + serviceMethod.path().toString())
							.setAuthorities(serviceMethod.authorities()).handler(h -> {
								try {
									method.invoke(controller, h);
								} catch (Exception e2) {
									e2.printStackTrace();
									HttpUtil.endResponse(h.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR);
								}
							});

				}
			}
		});

		controller.deployed();

		return this;
	}

	/** {@return the configured controller list} */
	public List<AbstractController> getControllers() {
		return controllers;
	}

	/**
	 * Sets the controllers used by the application.
	 * @param mControllers controller list
	 */
	public void setControllers(List<AbstractController> mControllers) {
		this.controllers = mControllers;
	}

	/** {@return the router} */
	public HttpRouter getRouter() {
		return router;
	}

	/**
	 * Sets the router.
	 *
	 * @param router new router
	 */
	public void setRouter(HttpRouter router) {
		this.router = router;
	}

	@Override
	public NodeType nodeType() {
		return NodeType.RestAPIApp;
	}

	/** {@return the endpoint configuration} */
	public HttpServerConfig getEndPointConfig() {
		return endPointConfig;
	}

	/**
	 * Sets the endpoint configuration.
	 *
	 * @param endPointConfig new endpoint configuration
	 */
	public void setEndPointConfig(HttpServerConfig endPointConfig) {
		this.endPointConfig = endPointConfig;
	}

	/** {@return whether the application endpoint is bound and accepting traffic} */
	public boolean isAcceptingHttpTraffic() {
		return switch (webServer) {
			case HttpServer server -> server.isAcceptingTraffic();
			case HttpProxyServer proxy -> proxy.isAcceptingTraffic();
			case null, default -> false;
		};
	}

	/** {@return the web server} */
	public AbstractServer<HttpMessageSocket<HttpRequest>> webServer() {
		return webServer;
	}

	/** {@return the basic auth provider} */
	public BasicAuthProvider getBasicAuthProvider() {
		return basicAuthProvider;
	}

	/**
	 * Sets the basic auth provider.
	 *
	 * @param basicAuthProvider new basic auth provider
	 */
	public void setBasicAuthProvider(BasicAuthProvider basicAuthProvider) {
		this.basicAuthProvider = basicAuthProvider;
	}

}
