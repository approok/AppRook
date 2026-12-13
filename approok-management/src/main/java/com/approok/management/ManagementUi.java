package com.approok.management;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;

import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.web.http.DefaultHttpRequestBodyHandler;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServerHandlerAdapter;
import com.approok.web.http.HttpServerResponse;
import com.approok.web.http.route.HttpRouteMatcher;
import com.approok.web.http.route.HttpRouter;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.ReferenceCountUtil;

/** Serves the management console and the initial administrator setup form. */
final class ManagementUi {

	private static final String RESOURCE_ROOT = "/com/approok/app/management-ui/";
	private static final String THEME_ROOT = "/com/approok/web/ui-theme/";
	private static final String SETUP_RESOURCE = "/com/approok/management/ui/setup.html";
	private static final String UI_PATH = "/ui";
	private static final String SETUP_ROUTE = UI_PATH + "/setup";
	private static final String HTML_CONTENT_TYPE = "text/html; charset=utf-8";
	private static final String PAGE_POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; "
			+ "font-src 'self'; connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'";
	private static final String SETUP_POLICY = "default-src 'none'; style-src 'self'; font-src 'self'; form-action 'self'; "
			+ "base-uri 'none'; frame-ancestors 'none'";
	private static final int MAX_FORM_BYTES = 4096;
	private static final int MIN_PASSWORD_LENGTH = 12;
	private static final int MAX_PASSWORD_LENGTH = 128;
	private static final Set<String> FORM_FIELDS = Set.of("userName", "setupCode", "password", "confirmPassword");

	private ManagementUi() {
	}

	static Prepared prepare(boolean setupPending) throws IOException {
		Asset index = load(RESOURCE_ROOT, "index.html", HTML_CONTENT_TYPE);
		String setupPage = setupPending ? loadSetupPage() : null;
		List<Asset> assets = index == null ? List.of() : List.of(
				require("app.js", "text/javascript; charset=utf-8"),
				require("cache-views.js", "text/javascript; charset=utf-8"),
				require("cluster-node-views.js", "text/javascript; charset=utf-8"),
				require("detail-timeline-view.js", "text/javascript; charset=utf-8"),
				require("http-server-views.js", "text/javascript; charset=utf-8"),
				require("infrastructure-history-view.js", "text/javascript; charset=utf-8"),
				require("maintenance-impact-view.js", "text/javascript; charset=utf-8"),
				require("management-api.js", "text/javascript; charset=utf-8"),
				require("management-dom.js", "text/javascript; charset=utf-8"),
				require("management-metrics.js", "text/javascript; charset=utf-8"),
				require("management-theme.js", "text/javascript; charset=utf-8"),
				require("management-view.js", "text/javascript; charset=utf-8"),
				require("mqtt-view.js", "text/javascript; charset=utf-8"),
				require("node-presentation.js", "text/javascript; charset=utf-8"),
				require("node-resource-history-view.js", "text/javascript; charset=utf-8"),
				require("node-timeline-view.js", "text/javascript; charset=utf-8"),
				require("nodes-inventory.js", "text/javascript; charset=utf-8"),
				require("overview-view.js", "text/javascript; charset=utf-8"),
				require("queue-consumer-views.js", "text/javascript; charset=utf-8"),
				require("space-grotesk-latin-wght-normal.woff2", "font/woff2"),
				require("space-grotesk-latin-ext-wght-normal.woff2", "font/woff2"),
				require("space-mono-latin-400-normal.woff2", "font/woff2"),
				require("space-mono-latin-ext-400-normal.woff2", "font/woff2"),
				require("space-mono-latin-700-normal.woff2", "font/woff2"),
				require("space-mono-latin-ext-700-normal.woff2", "font/woff2"),
				require("stream-view.js", "text/javascript; charset=utf-8"),
				require("styles.css", "text/css; charset=utf-8"),
				require(THEME_ROOT, "theme.css", "text/css; charset=utf-8"),
				require(THEME_ROOT, "inter-variable.woff2", "font/woff2"),
				require("tcp-server-views.js", "text/javascript; charset=utf-8"),
				require("telemetry-health-view.js", "text/javascript; charset=utf-8"),
				require("traffic-history-view.js", "text/javascript; charset=utf-8"),
				require("performance-history-view.js", "text/javascript; charset=utf-8"),
				require("traffic-view.js", "text/javascript; charset=utf-8"));
		return new Prepared(index, assets, setupPage);
	}

	static void register(HttpRouter router, ManagementSetup setup, Prepared prepared) throws IOException {
		Asset index = prepared.index();
		if (index == null && setup == null) {
			return;
		}
		if (setup != null) {
			registerSetup(router, setup, prepared.setupPage());
		}
		route(router, HttpMethod.GET, UI_PATH, "*", context -> {
			String uri = context.request().uri();
			int queryStart = uri.indexOf('?');
			String path = queryStart < 0 ? uri : uri.substring(0, queryStart);
			if (!path.endsWith("/")) {
				redirect(context.response(), HttpResponseStatus.TEMPORARY_REDIRECT, "ui/");
				return;
			}
			serveConsole(context, index, setup);
		});
		route(router, HttpMethod.GET, UI_PATH + "/index.html", "*", context -> serveConsole(context, index, setup));

		if (index == null) {
			return;
		}
		for (Asset asset : prepared.assets()) {
			route(router, HttpMethod.GET, UI_PATH + "/" + asset.name(), "*", context -> serve(context, asset));
		}
		route(router, HttpMethod.POST, UI_PATH + "/session", ManagementUserRepository.ADMIN_AUTHORITY, context -> {
			var response = context.response();
			response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
			response.setStatus(HttpResponseStatus.NO_CONTENT).end();
		});
	}

	private static String loadSetupPage() throws IOException {
		try (var input = ManagementUi.class.getResourceAsStream(SETUP_RESOURCE)) {
			if (input == null) {
				throw new IOException("Missing management setup form");
			}
			return new String(input.readAllBytes(), StandardCharsets.UTF_8);
		}
	}

	private static void registerSetup(HttpRouter router, ManagementSetup setup, String page) throws IOException {
		var app = (ManagementApplication) router.getApplication();
		String root = HttpRouteMatcher.path(app.getEndPointConfig().getRootPath());
		String path;
		try {
			path = new URI(null, null, ("/".equals(root) ? "" : root) + SETUP_ROUTE, null).toASCIIString();
		} catch (URISyntaxException failure) {
			throw new IOException("Invalid management setup path", failure);
		}
		String canonicalPath = path + "/";
		guardSetupBody(app, canonicalPath);
		route(router, HttpMethod.GET, SETUP_ROUTE, "*", context -> {
			String target = context.request().uri();
			if (path.equals(target)) {
				redirect(context.response(), HttpResponseStatus.SEE_OTHER, setup.isPending() ? "setup/" : "./");
			} else if (!canonicalPath.equals(target)) {
				status(context.response(), HttpResponseStatus.NOT_FOUND);
			} else if (!tls(context.request().getSocket())) {
				status(context.response(), HttpResponseStatus.FORBIDDEN);
			} else if (!setup.isPending()) {
				redirect(context.response(), HttpResponseStatus.SEE_OTHER, "../");
			} else {
				serveSetup(context.response(), page, HttpResponseStatus.OK, "");
			}
		});
		route(router, HttpMethod.POST, SETUP_ROUTE, "*", context -> {
			if (!canonicalPath.equals(context.request().uri())) {
				status(context.response(), HttpResponseStatus.NOT_FOUND);
			} else {
				submitSetup(context, app, setup, page);
			}
		});
	}

	private static void guardSetupBody(ManagementApplication app, String canonicalPath) {
		var server = app.webServer();
		var connected = server.getClientConnected();
		server.onClientConnected(socket -> {
			var pipeline = socket.pipeline();
			if (pipeline.get(SetupBodyGuard.class) == null) {
				pipeline.addBefore(pipeline.context(HttpServerHandlerAdapter.class).name(), "managementSetupBody",
						new SetupBodyGuard(canonicalPath));
			}
			if (connected != null) {
				connected.handle(socket);
			}
		});
	}

	/**
	 * Checks request body limits for the first-run setup endpoints before passing data downstream.
	 */
	private static final class SetupBodyGuard extends ChannelInboundHandlerAdapter {
		private final String path;
		private boolean rejecting;
		private HttpRequest formRequest;

		private SetupBodyGuard(String path) {
			this.path = path;
		}

		@Override
		public void channelRead(ChannelHandlerContext context, Object message) {
			if (rejecting) {
				ReferenceCountUtil.release(message);
				return;
			}
			if (message instanceof HttpRequest request && HttpMethod.POST.equals(request.method()) && path.equals(request.uri())) {
				HttpResponseStatus rejection = rejectSetupHeaders(request, context);
				if (rejection != null) {
					rejecting = true;
					ReferenceCountUtil.release(message);
					var response = new HttpServerResponse(context, request.protocolVersion(), rejection, false);
					response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
					response.endAndClose();
					return;
				}
				// Decode the complete bounded form in the route, even if percent escapes cross chunk boundaries.
				formRequest = request;
				request.handler(new DefaultHttpRequestBodyHandler(request) {
					@Override
					public void handleRequestBody(Buffer chunk) {
						Buffer body = request.getBody();
						if (body == null) {
							body = Buffer.buffer();
							request.setBody(body);
						}
						int accepted = Math.min(chunk.length(), MAX_FORM_BYTES + 1 - body.length());
						if (accepted > 0) {
							body.appendBuffer(chunk, 0, accepted);
						}
					}

					@Override
					public void handleEnd() {
						try {
							super.handleEnd();
						} finally {
							clearBody(request);
							formRequest = null;
						}
					}
				});
			}
			context.fireChannelRead(message);
		}

		@Override
		public void channelInactive(ChannelHandlerContext context) {
			if (formRequest != null) {
				clearBody(formRequest);
				formRequest = null;
			}
			context.fireChannelInactive();
		}
	}

	private static void clearBody(HttpRequest request) {
		Buffer body = request.getBody();
		if (body != null) {
			body.byteBuf().setZero(0, body.length());
			body.release();
			request.setBody(null);
		}
	}

	private static HttpResponseStatus rejectSetupHeaders(HttpRequest request, ChannelHandlerContext socket) {
		if (!tls(socket) || !sameOrigin(request)) {
			return HttpResponseStatus.FORBIDDEN;
		}
		String contentType = onlyHeader(request, HttpHeaderNames.CONTENT_TYPE);
		if (contentType == null || !HttpHeaderValues.APPLICATION_X_WWW_FORM_URLENCODED.toString()
				.equals(contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT))) {
			return HttpResponseStatus.BAD_REQUEST;
		}
		return null;
	}

	private static void submitSetup(HttpRoutingContext context, ManagementApplication app, ManagementSetup setup,
			String page) {
		var request = context.request();
		var response = context.response();
		HttpResponseStatus rejection = rejectSetupHeaders(request, request.getSocket());
		if (rejection != null) {
			status(response, rejection);
			return;
		}
		if (!setup.isPending()) {
			status(response, HttpResponseStatus.CONFLICT);
			return;
		}
		SetupForm form = readForm(request);
		if (form == null) {
			serveSetup(response, page, HttpResponseStatus.BAD_REQUEST, "Check the fields and submit the form again.");
			return;
		}
		if (!setup.matchesCode(form.setupCode().strip())) {
			if (setup.isPending()) {
				serveSetup(response, page, HttpResponseStatus.FORBIDDEN, "The setup code is invalid.");
			} else {
				status(response, HttpResponseStatus.CONFLICT);
			}
			return;
		}
		if (!validUserName(form.userName())) {
			serveSetup(response, page, HttpResponseStatus.BAD_REQUEST,
					"Enter a username of up to 64 characters without a colon or surrounding whitespace.");
			return;
		}
		if (!validPassword(form.password()) || !form.password().equals(form.confirmPassword())) {
			serveSetup(response, page, HttpResponseStatus.BAD_REQUEST,
					"Use a password of 12 to 128 characters and enter it again to confirm.");
			return;
		}

		String userName = form.userName();
		char[] password = form.password().toCharArray();
		try {
			app.runOnWorker(ignored -> createAdministrator(response, setup, page, userName, password, app));
		} catch (RejectedExecutionException stopped) {
			Arrays.fill(password, '\0');
			status(response, HttpResponseStatus.SERVICE_UNAVAILABLE);
		}
	}

	private static void createAdministrator(HttpServerResponse response, ManagementSetup setup, String page,
			String userName, char[] password, ManagementApplication app) {
		try {
			setup.createAdministrator(userName, password);
			redirect(response, HttpResponseStatus.SEE_OTHER, "../");
		} catch (FileAlreadyExistsException initialized) {
			status(response, HttpResponseStatus.CONFLICT);
		} catch (IOException | RuntimeException failure) {
			app.logger().warn("Could not create the initial management administrator.");
			serveSetup(response, page, HttpResponseStatus.INTERNAL_SERVER_ERROR,
					"Could not create the administrator. Try again or check the server log.");
		} finally {
			Arrays.fill(password, '\0');
		}
	}

	private static SetupForm readForm(HttpRequest request) {
		Buffer body = request.getBody();
		if (body == null || body.length() > MAX_FORM_BYTES) {
			return null;
		}
		try {
			var fields = new QueryStringDecoder(body.toString(), StandardCharsets.UTF_8, false, FORM_FIELDS.size() + 1, true)
					.parameters();
			if (!fields.keySet().equals(FORM_FIELDS) || fields.values().stream().anyMatch(values -> values.size() != 1)) {
				return null;
			}
			return new SetupForm(fields.get("userName").getFirst(), fields.get("setupCode").getFirst(),
					fields.get("password").getFirst(), fields.get("confirmPassword").getFirst());
		} catch (IllegalArgumentException invalid) {
			return null;
		}
	}

	private static boolean validUserName(String name) {
		try {
			ManagementUserRepository.validateUserName(name);
			return name.length() <= 64 && name.equals(name.strip());
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	private static boolean validPassword(String password) {
		return password.length() >= MIN_PASSWORD_LENGTH && password.length() <= MAX_PASSWORD_LENGTH
				&& !password.isBlank() && password.codePoints().noneMatch(Character::isISOControl);
	}

	private static boolean tls(ChannelHandlerContext socket) {
		var handler = socket.pipeline().get(SslHandler.class);
		return handler != null && handler.handshakeFuture().isSuccess();
	}

	private static boolean sameOrigin(HttpRequest request) {
		String host = onlyHeader(request, HttpHeaderNames.HOST);
		String header = onlyHeader(request, HttpHeaderNames.ORIGIN);
		if (host == null || header == null) {
			return false;
		}
		try {
			URI expected = URI.create("https://" + host);
			URI actual = URI.create(header);
			return httpsAuthority(expected) && httpsAuthority(actual)
					&& expected.getHost().equalsIgnoreCase(actual.getHost())
					&& effectivePort(expected) == effectivePort(actual);
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	private static boolean httpsAuthority(URI uri) {
		return "https".equals(uri.getScheme()) && uri.getHost() != null
				&& uri.getRawAuthority().equalsIgnoreCase(uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort()))
				&& uri.getPort() != 0 && uri.getPort() <= 65535
				&& uri.getRawPath().isEmpty() && uri.getRawQuery() == null && uri.getRawFragment() == null;
	}

	private static int effectivePort(URI uri) {
		return uri.getPort() == -1 ? 443 : uri.getPort();
	}

	private static String onlyHeader(HttpRequest request, CharSequence name) {
		var values = request.headers().getAll(name);
		return values.size() == 1 ? values.getFirst() : null;
	}

	private static void serveConsole(HttpRoutingContext context, Asset page, ManagementSetup setup) {
		if (setup != null && setup.isPending()) {
			redirect(context.response(), HttpResponseStatus.SEE_OTHER, "setup/");
		} else if (page == null) {
			status(context.response(), HttpResponseStatus.NOT_FOUND);
		} else {
			context.response().headers().set("Content-Security-Policy", PAGE_POLICY);
			serve(context, page);
		}
	}

	private static void serveSetup(HttpServerResponse response, String page, HttpResponseStatus code, String error) {
		response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		response.headers().set("Content-Security-Policy", SETUP_POLICY);
		// Preserve the Origin header on a same-origin browser form POST.
		response.headers().set("Referrer-Policy", "same-origin");
		response.headers().set("X-Content-Type-Options", "nosniff");
		String notice = error.isEmpty() ? "" : "<p class=\"form-error\" role=\"alert\">"
				+ "<span class=\"form-error-icon\" aria-hidden=\"true\">!</span><span>" + error + "</span></p>";
		response.headers().set(HttpHeaderNames.CONTENT_TYPE, HTML_CONTENT_TYPE);
		response.setStatus(code);
		response.content().writeCharSequence(page.replace("<!-- SETUP_ERROR -->", notice), StandardCharsets.UTF_8);
		response.end();
	}

	private static void redirect(HttpServerResponse response, HttpResponseStatus code, String location) {
		response.headers().set(HttpHeaderNames.LOCATION, location);
		status(response, code);
	}

	private static void status(HttpServerResponse response, HttpResponseStatus code) {
		response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store");
		response.setStatus(code).end();
	}

	private static void route(HttpRouter router, HttpMethod method, String path, String authority,
			Handler<HttpRoutingContext> handler) {
		var route = router.route(method, path).setAuthorities(authority);
		route.handler(context -> {
			if (HttpRouteMatcher.path(context.request().uri()).equals(route.getPath().getPath())) {
				handler.handle(context);
			} else if (context.getRoutes().getLast() == route) {
				context.response().setStatus(HttpResponseStatus.NOT_FOUND).end();
			} else {
				context.next();
			}
		});
	}

	private static Asset load(String resourceRoot, String name, String contentType) throws IOException {
		try (var stream = ManagementUi.class.getResourceAsStream(resourceRoot + name)) {
			return stream == null ? null : new Asset(name, contentType, stream.readAllBytes());
		}
	}

	private static Asset require(String name, String contentType) throws IOException {
		return require(RESOURCE_ROOT, name, contentType);
	}

	private static Asset require(String resourceRoot, String name, String contentType) throws IOException {
		Asset asset = load(resourceRoot, name, contentType);
		if (asset == null) {
			throw new IOException("Missing embedded management console asset " + name);
		}
		return asset;
	}

	private static void serve(HttpRoutingContext context, Asset asset) {
		var response = context.response();
		response.headers().set(HttpHeaderNames.CONTENT_TYPE, asset.contentType());
		response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-cache");
		response.headers().set("X-Content-Type-Options", "nosniff");
		response.content().writeBytes(asset.bytes());
		response.end();
	}

	/**
	 * Holds one UI asset and the content type used to serve it.
	 */
	private record Asset(String name, String contentType, byte[] bytes) {
	}

	/**
	 * Bundles the index, static assets, and setup page for route installation.
	 */
	record Prepared(Asset index, List<Asset> assets, String setupPage) {
	}

	/**
	 * Holds the values submitted by the first-run setup form.
	 */
	private record SetupForm(String userName, String setupCode, String password, String confirmPassword) {
	}
}
