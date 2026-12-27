package com.approok.web.http.route;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import com.auth0.jwt.exceptions.InvalidClaimException;
import com.auth0.jwt.exceptions.TokenExpiredException;
import com.approok.core.app.WiApplication;
import com.approok.core.async.Handler;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.documentation.ChannelDocument.FieldLocation;
import com.approok.core.json.JsonObject;
import com.approok.core.type.AuthType;
import com.approok.core.utils.AppRookUUID;
import com.approok.security.Token;
import com.approok.web.HttpUtil;
import com.approok.web.WebSecurity;
import com.approok.web.app.AbstractWebApplication;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServer;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpStaticFileHandler;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Registers routes and dispatches matching requests after access checks. Middleware
 * routes pass control through the request routing context. Terminal handlers can be
 * advertised to the gateway.
 */
public class HttpRouter implements Handler<HttpRequest> {

	private final Map<String, HttpRoute> mRoutes = new ConcurrentHashMap<>();
	private volatile Runnable routesChanged = () -> {};
    private final java.util.concurrent.CopyOnWriteArrayList<Runnable> routeListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
	private Handler<HttpRequest> onResourceNotFound;
	private HttpServer httpServer;
	private final WebSecurity webSecurity;
	private final OAuthResourceServer oauthResourceServer;
	private final Map<BrowserRoute, HttpRoute> browserAuthenticationRoutes = new ConcurrentHashMap<>();
	/**
	 * Pairs an HTTP method and browser authentication route for registration.
	 */
	private record BrowserRoute(HttpMethod method, String path) {}
	private WiApplication application;
	private final Map<String, AtomicInteger> routeOrders = new ConcurrentHashMap<>();
	
	/**
	 * Creates a router with application-backed access checking.
	 * @param application runtime that owns the routes
	 */
	public HttpRouter(WiApplication application) {
		this.setApplication(application);
		this.webSecurity = WebSecurity.create(application);
		if (application instanceof RestAPIApplication rest && rest.getEndPointConfig() != null) {
			var endpoint = rest.getEndPointConfig();
			var config = endpoint.getHttpSecurityConfig().getOauthResourceServer();
			if (config != null && endpoint.isWebSocketEnabled()) {
				throw new IllegalArgumentException("An OAuth resource server endpoint cannot also enable WebSockets");
			}
			oauthResourceServer = config == null ? null : new OAuthResourceServer(config);
		} else {
			oauthResourceServer = null;
		}
	}

	/** Releases the issuer HTTP client when its REST listener stops. */
	public void closeOAuthResourceServer() {
		if (oauthResourceServer != null) oauthResourceServer.close();
	}

	/**
	 * Registers a browser callback whose handler validates its own OAuth state.
	 *
	 * @param path the route path
	 * @param handler the callback to invoke for this operation
	 */
	public void oauthCallback(String path, Handler<HttpRoutingContext> handler) {
		if (oauthResourceServer == null) {
			throw new IllegalStateException("OAuth callbacks require an OAuth resource server");
		}
		browserAuthenticationGet(path, handler);
	}

	/**
	 * Registers an exact GET browser endpoint that implements its own state or session validation.
	 *
	 * @param path the route path
	 * @param handler the callback to invoke for this operation
	 */
	public void browserAuthenticationGet(String path, Handler<HttpRoutingContext> handler) {
		browserAuthenticationRoute(HttpMethod.GET, path, handler);
	}

	/**
	 * Registers an exact endpoint whose handler validates browser credentials and the origin of
	 * mutations.
	 *
	 * @param method the HTTP request method
	 * @param path the route path
	 * @param handler the callback to invoke for this operation
	 */
	public void browserAuthenticationRoute(HttpMethod method, String path, Handler<HttpRoutingContext> handler) {
		HttpRoute browserRoute = route(method, path);
		String requestPath = HttpRouteMatcher.path(browserRoute.getPath().getPath());
		if (browserAuthenticationRoutes.putIfAbsent(new BrowserRoute(method, requestPath), browserRoute) != null) {
			throw new IllegalArgumentException("Duplicate browser authentication path");
		}
		browserRoute.handler(handler);
	}

	@Override
	public void handle(HttpRequest req) {
		try {

			List<HttpRoute> routes = getRoute(req);
			if (routes != null) {
				if (!routes.isEmpty() && !browserAuthenticationRoutes.isEmpty()
						&& browserAuthenticationRoutes.get(new BrowserRoute(req.method(), HttpRouteMatcher.path(req.uri()))) == routes.getLast()) {
					var context = new HttpRoutingContext(this, req, List.of(routes.getLast()), null, 0);
					webSecurity.checkEndPointAccessPermission(context);
					return;
				}
				if (oauthResourceServer != null && !routes.isEmpty()) {
					HttpRoutingContext context = new HttpRoutingContext(this, req, routes, routes.getFirst(), 0);
					oauthResourceServer.authorize(context, () -> dispatchOAuthRoute(context));
					return;
				}
				if (routes.stream().anyMatch(p -> p.getPath().getStaticFile() != null)) {
					routes = routes.stream().filter(p -> p.getPath().getStaticFile() != null).toList();
					HttpStaticFileHandler.of(this, routes.get(0)).handle(new HttpRoutingContext(req));
				} else {

					if (!routes.isEmpty()) {
						// Handler for check authorities for all request
						HttpRoutingContext h = new HttpRoutingContext(this, req, routes, routes.get(0), 0);
						HttpRoute firstRoute = routes.get(0);
						HttpRoute targetRoute = routes.get(routes.size() - 1);

						getWebSecurity().checkAccessAuthority(targetRoute, h.request(),
								runAuth -> {
									if (runAuth.succeeded()) {
										try {
											if (getApplication() instanceof AbstractWebApplication aw) {
												JsonObject jsonObjectResult = new JsonObject();
												if (runAuth.result() != null && runAuth.result().getString("status").equals("failed")) {
													if (aw.getEndPointConfig().getHttpSecurityConfig().getAuthType() == AuthType.TOKEN) {
														Token token = (Token) runAuth.result().getValue("token");
														jsonObjectResult.put("status", "failed");
														if (token.getExceptionType().equals(TokenExpiredException.class)) {
															jsonObjectResult.put("expired", true);
															jsonObjectResult.put("error",
																	token.getExceptionMessage());
														} else if (token.getExceptionType().equals(InvalidClaimException.class)) {
															jsonObjectResult.put("invalidClaim", true);
															jsonObjectResult.put("error",
																	token.getExceptionMessage());
														} else {
															jsonObjectResult.put("error", "Invalid token.");
														}
														HttpUtil.endResponse(h.response(), HttpResponseStatus.UNAUTHORIZED, jsonObjectResult);
													}
													if (aw.getEndPointConfig().getHttpSecurityConfig().getAuthType() == AuthType.BASIC) {
														HttpUtil.endResponse(h.response(), HttpResponseStatus.UNAUTHORIZED, "Authentication failed!");
													}
												} else {
												
													h.data().put("auth", runAuth.result());
													h.invoke(firstRoute.handler());

												}
											} else {
												h.invoke(firstRoute.handler());
											}
										} catch (Exception e) {
											e.printStackTrace();
											HttpUtil.endResponse(h.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR, e.getMessage());
										}
									} else {
										if (getApplication() instanceof AbstractWebApplication aw
												&& aw.getEndPointConfig().getHttpSecurityConfig().getAuthType() == AuthType.BASIC) {
											h.response().headers().set(HttpHeaderNames.WWW_AUTHENTICATE,
													"Basic realm=\"AppRook\", charset=\"UTF-8\"");
										}
										HttpUtil.endResponse(h.response(), HttpResponseStatus.UNAUTHORIZED, runAuth.cause().getMessage());
									}
								});

					} else {
						HttpUtil.throwResourceNotFound(req);

					}
				}

			} else {
				java.util.Set<String> allowed = allowedMethods(req.uri());
				if (!allowed.isEmpty()) {
					HttpRoutingContext h = new HttpRoutingContext(req);
					h.response().headers().set("Allow", String.join(", ", allowed));
					HttpUtil.endResponse(h.response(), HttpResponseStatus.METHOD_NOT_ALLOWED);
				} else HttpUtil.throwResourceNotFound(req);
				if (getOnResourceNotFound() != null) {
					getOnResourceNotFound().handle(req);
				}
			}
        } catch (IllegalArgumentException badPath) {
            HttpUtil.endResponse(new HttpRoutingContext(req).response(), HttpResponseStatus.BAD_REQUEST);
        } catch (Exception failure) {
            HttpUtil.endResponse(new HttpRoutingContext(req).response(), HttpResponseStatus.INTERNAL_SERVER_ERROR);
        }
	}

	private void dispatchOAuthRoute(HttpRoutingContext context) {
		List<HttpRoute> routes = context.getRoutes();
		HttpRoute target = routes.getLast();
		if (target.getPath().getStaticFile() != null) {
			HttpStaticFileHandler.of(this, target).handle(context);
		} else {
			context.invoke(routes.getFirst().handler());
		}
	}

	/**
	 * Finds the ordered routes that apply to the request.
	 * @param req request to match
	 * @return dispatch routes, or null if no terminal route matches
	 * @throws Exception if evaluating the route fails
	 */
	public List<HttpRoute> getRoute(HttpRequest req) throws Exception {
		String path = HttpRouteMatcher.path(req.uri());
		HttpRoute target = target(path, req.method().name());
		if (target == null) return null;
		// Keep existing prefix-handler chains, but never advertise explicit middleware.
		List<HttpRoute> routes = mRoutes.values().stream()
				.filter(r -> r != target && r.handler() != null && r.getPath().isEnabled())
				.filter(r -> r.isMiddleware() || !r.getPath().getPath().equals(path))
				.filter(r -> HttpRouteMatcher.within(path, r.getPath().getPath()))
				.filter(r -> r.getPath().getMethod() == null || r.getPath().getMethod().equals(req.method()))
				.sorted(java.util.Comparator.comparingInt(r -> r.getPath().getOrder()))
				.collect(Collectors.toCollection(java.util.ArrayList::new));
		routes.add(target);
		return routes;
	}

	private boolean terminal(HttpRoute r) {
		return !r.isMiddleware() && r.getPath().isEnabled()
				&& (r.handler() != null || r.getPath().getStaticFile() != null);
	}

	private HttpRouteDescriptor descriptor(HttpRoute r) {
		boolean parent = application instanceof RestAPIApplication rest
				&& rest.getEndPointConfig().isOnNotFoundHandleParentPath();
		HttpPath p = r.getPath();
		return new HttpRouteDescriptor(p.getMethod() == null ? null : p.getMethod().name(),
				p.getPath(), p.getStaticFile() != null || parent);
	}

	private List<HttpRoute> matchingPath(String path) {
		List<HttpRoute> matches = mRoutes.values().stream().filter(this::terminal)
				.filter(r -> descriptor(r).specificity(path) >= 0).toList();
		int best = matches.stream().mapToInt(r -> descriptor(r).specificity(path)).max().orElse(-1);
		return matches.stream().filter(r -> descriptor(r).specificity(path) == best).toList();
	}

	private HttpRoute target(String path, String method) {
		return matchingPath(path).stream().filter(route -> descriptor(route).accepts(method))
				.sorted(Comparator.comparingInt(route -> route.getPath().getOrder())).findFirst().orElse(null);
	}

	/**
	 * Returns collection of allowed methods.
	 *
	 * @param uri URI for this operation
	 * @return collection of allowed methods
	 */
	public java.util.Set<String> allowedMethods(String uri) {
		java.util.Set<String> methods = new java.util.TreeSet<>();
		matchingPath(HttpRouteMatcher.path(uri)).forEach(r -> {
			if (r.getPath().getMethod() != null) methods.add(r.getPath().getMethod().name());
		});
		return methods;
	}

	/** {@return current gateway descriptors for terminal routes with runnable handlers} */
	public List<HttpRouteDescriptor> routeDescriptors() {
		return mRoutes.values().stream().filter(this::terminal).map(this::descriptor).distinct()
				.sorted(java.util.Comparator.comparing(HttpRouteDescriptor::path)
						.thenComparing(r -> r.method() == null ? "" : r.method())).toList();
	}

	/**
	 * The effective route address and the documentation supplied at registration.
	 *
	 * @param route the HTTP route and its policy
	 * @param document the documentation attached to the route or handler
	 */
	public record DocumentedRoute(HttpRouteDescriptor route, ChannelDocument document) {}

	/** {@return a snapshot of active terminal handlers with documentation} */
	public List<DocumentedRoute> documentedRoutes() {
		return mRoutes.values().stream()
				.filter(route -> terminal(route) && route.handler() != null)
				.sorted(Comparator.comparing((HttpRoute route) -> route.getPath().getPath())
						.thenComparingInt(route -> route.getPath().getOrder()))
				.flatMap(route -> route.document().stream().map(doc -> new DocumentedRoute(descriptor(route), doc)))
				.toList();
	}

	/** {@return portable OpenAPI operations explicitly enabled by their effective handlers} */
	public Map<HttpRouteDescriptor, String> gatewayOperations() {
		Map<HttpRouteDescriptor, String> operations = new HashMap<>();
		for (HttpRoute route : mRoutes.values()) {
			var selectedDocument = route.gatewayDocument();
			if (selectedDocument.isEmpty() || !terminal(route) || route.handler() == null) continue;
			HttpRouteDescriptor descriptor = descriptor(route);
			if (!HttpOpenApi.supports(descriptor) || target(descriptor.path(), descriptor.method()) != route) continue;
			try {
				ChannelDocument document = selectedDocument.orElseThrow();
				if (document.input().fields().stream().anyMatch(field -> field.location() == FieldLocation.PATH)) {
					throw new IllegalArgumentException("A fixed HTTP route cannot declare a path parameter");
				}
				operations.put(descriptor, HttpOpenApi.operation(document).encode());
			} catch (IllegalArgumentException invalidDocument) {
				getApplication().logger().warn("OpenAPI document omitted for " + descriptor.method() + " "
						+ descriptor.path() + ": " + invalidDocument.getMessage());
			}
		}
		return Map.copyOf(operations);
	}

	/**
	 * Sets the routes changed.
	 *
	 * @param handler callback invoked with the operation result
	 */
	public void onRoutesChanged(Runnable handler) { routesChanged = java.util.Objects.requireNonNull(handler); }
    /**
     * Registers a listener for route mutations.
     * @param listener non-null callback
     * @return handle that removes the listener when closed
     */
    public AutoCloseable addRoutesChangedListener(Runnable listener) {
        routeListeners.add(java.util.Objects.requireNonNull(listener));
        return () -> routeListeners.remove(listener);
    }
    private void notifyRoutesChanged() {
        try { routesChanged.run(); }
        catch (RuntimeException failure) { getApplication().logger().error(failure); }
        finally {
            for (Runnable listener : routeListeners) {
                try { listener.run(); }
                catch (RuntimeException failure) { getApplication().logger().error(failure); }
            }
        }
    }
    /**
     * Removes the matching route from this HTTP router.
     *
     * @param name name for this operation
     */
    public void removeRoute(String name) {
        removeRouteAsync(name).onFailure(failure -> getApplication().logger().error(failure));
    }

    /**
     * Removes a named route and reports the application outcome.
     * @param name registered route name
     * @return future for completing the mutation
     */
    public com.approok.core.async.Future<Void> removeRouteAsync(String name) {
        return mutate(() -> mRoutes.remove(name));
    }

    private com.approok.core.async.Future<Void> mutate(Runnable change) {
        Runnable apply = () -> { change.run(); notifyRoutesChanged(); };
        if (application instanceof RestAPIApplication rest) return rest.applyRouteMutation(apply);
        apply.run();
        return com.approok.core.async.Future.succeededFuture();
    }

	/**
	 * Add a static file or directory route
	 *
	 * @param name name for this operation
	 * @param path filesystem or resource path to use
	 * @param virtualDir virtual directory for this operation
	 * @return the route file result
	 */
	public HttpRoute routeFile(String name, String path, Path virtualDir) {
		return route(name, path, null, null, virtualDir);
	}

	/**
	 * Add a named {@link HttpRoute} that matches the specified path
	 *
	 * @param name name for this operation
	 * @param path filesystem or resource path to use
	 * @param method method for this operation
	 * @return the route result
	 */
	public HttpRoute route(String name, String path, HttpMethod method) {
		return route(name, path, null, method);

	}

	/**
	 * Add a named {@link HttpRoute} that matches the specified path and given
	 * parameters
	 *
	 * @param name name for this operation
	 * @param path filesystem or resource path to use
	 * @param authorities authorities for this operation
	 * @param method method for this operation
	 * @return the route result
	 */
	public HttpRoute route(String name, String path, String authorities, HttpMethod method) {
		return route(name, path, authorities, method, null);
	}

	/**
	 * Add a named {@link HttpRoute} that matches the specified path and given
	 * parameters
	 *
	 * @param name name for this operation
	 * @param path filesystem or resource path to use
	 * @param authorities authorities for this operation
	 * @param method method for this operation
	 * @param virtualDir virtual directory for this operation
	 * @return the route result
	 */
	public HttpRoute route(String name, String path, String authorities, HttpMethod method, Path virtualDir) {
	    try {
	        String routePath = "";
	        if (getApplication() instanceof RestAPIApplication) {
	            routePath = ((RestAPIApplication) getApplication())
	                .getEndPointConfig()
	                .getRootPath();
	        } else if (Boolean.TRUE.equals(getApplication().attribute("isHttpDiscoveryServer"))) {
	            routePath = ((HttpDiscoveryServerConfig) getApplication()
	                .getClusterConfig()
	                .getDiscoverySpiConfig()
	                .getHttpDiscoveryServerConfig())
	                .getRootPath() + "/";
	        }

	        HttpPath httpPath = null;
	        String sPath = "";
	        if (path.isEmpty() || "/".equals(path)) {
	            sPath = (routePath.endsWith("/") ? routePath.substring(0, routePath.length() - 1) : routePath) + "/";
	        } else {
	            sPath = (routePath.endsWith("/") ? routePath.substring(0, routePath.length() - 1) : routePath)
	                + (path.startsWith("/") ? path : "/" + path);
	        }

	    
	        String relPath = normalizePath(path);
	        String parent = parentPath(relPath);
	        int depth = pathDepth(relPath);

	        int base = depthBase(depth);
	        int order;
	        
	        if (parent == null) {
	            order = 0;
	        } else {
	            int index = routeOrders
	                    .computeIfAbsent(parent, k -> new AtomicInteger(0))
	                    .getAndIncrement();
	            order = base + index;
	        }
	      

	        if (virtualDir == null) {
	            httpPath = new HttpPath(sPath, name, method, order, true);
	        } else {
	            httpPath = new HttpPath(sPath, virtualDir, order, true);
	        }

	        HttpRouteImpl route = new HttpRouteImpl(httpPath, this::mutate);
	        if (authorities != null) {
	            route.setAuthorities(authorities);
	        }
	        route.register(() -> mRoutes.put(name, route));
	        logRoute(httpPath.getPath(), method);
	        return route;
	    } catch (Exception e) {
	        e.printStackTrace();
	        return null;
	    }
	}


	/**
	 * Creates a route for a specific method and path.
	 * @param method supported HTTP method
	 * @param path request path or a supported prefix pattern
	 * @return route to configure with a handler
	 */
	public HttpRoute route(HttpMethod method, String path) {
		return route(AppRookUUID.timeBasedUUID().toString(), path, method);
	}

	/**
	 * Add a {@link HttpRoute} that matches the specified path for any method
	 *
	 * @param path URI paths that begin with this path will match
	 * @return the route result
	 */
	public HttpRoute route(String path) {
		return route(AppRookUUID.timeBasedUUID().toString(), path, null);
	}

	/**
	 * Add a {@link HttpRoute} for all request
	 *
	 * @return the route
	 */
	public HttpRoute route() {
		return route(AppRookUUID.timeBasedUUID().toString(), "/", null);
	}

	/**
	 * Get the resource not found handler
	 *
	 * @return the on resource not found
	 */
	public Handler<HttpRequest> getOnResourceNotFound() {
		return onResourceNotFound;
	}

	/**
	 * Set the resource not found handler
	 * <p>
	 * If the {@link HttpRouter} can not any matched {@link HttpRoute} for the
	 * request this handler is automatically called
	 *
	 * @param onResourceNotFound callback for the on resource not found event
	 */
	public void onResourceNotFound(Handler<HttpRequest> onResourceNotFound) {
		this.onResourceNotFound = onResourceNotFound;
	}

	private void logRoute(String path, HttpMethod method) {

		getApplication().logger().info("A router endpoint is registered on Http Server. Method -> " + "["
				+ method + "] Path -> ~" +
				path);
	}

	/** {@return the HTTP server} */
	public HttpServer getHttpServer() {
		return httpServer;
	}

	/**
	 * Sets the HTTP server.
	 *
	 * @param httpServer new HTTP server
	 */
	public void setHttpServer(HttpServer httpServer) {
		this.httpServer = httpServer;
	}

	/** {@return the web security} */
	public WebSecurity getWebSecurity() {
		return webSecurity;
	}

	/** {@return the application} */
	public WiApplication getApplication() {
		return application;
	}

	/**
	 * Sets the application.
	 *
	 * @param application new application
	 */
	public void setApplication(WiApplication application) {
		this.application = application;
	}
	
	private String normalizePath(String path) {
	    if (path == null || path.isEmpty() || "/".equals(path)) {
	        return "/";
	    }
	    return path.startsWith("/") ? path : "/" + path;
	}

	private String parentPath(String path) {
	    String p = normalizePath(path);
	    if ("/".equals(p)) {
	        return null;
	    }
	    int idx = p.lastIndexOf('/');
	    if (idx <= 0) {
	        return "/"; 
	    }
	    return p.substring(0, idx);
	}
	
	private int pathDepth(String path) {
	    String p = normalizePath(path);
	    if ("/".equals(p)) {
	        return 0;
	    }
	    return (int) Arrays.stream(p.split("/"))
	            .filter(s -> !s.isEmpty())
	            .count();
	}
	
	private int depthBase(int depth) {
	    if (depth <= 0) {
	        return 0;
	    }
	    // depth=1 -> 10^(1+2) = 1000
	    // depth=2 -> 10^(2+2) = 10000
	    // depth=3 -> 10^(3+2) = 100000
	    return (int) Math.pow(10, depth + 2);
	}


}
