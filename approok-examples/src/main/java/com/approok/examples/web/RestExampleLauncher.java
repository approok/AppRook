package com.approok.examples.web;

import static com.approok.core.documentation.ChannelDocument.FieldLocation.QUERY;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import com.approok.core.async.Future;
import com.approok.core.buffer.Buffer;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.examples.support.ExampleSupport;
import com.approok.examples.support.LoopbackTls;
import com.approok.web.HttpUtil;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.DefaultHttpResponseBodyHandler;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.client.HttpClient;
import com.approok.web.http.client.HttpClientRequest;
import com.approok.web.http.route.HttpRouteMatcher;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.ssl.SslHandler;

/** Serves and checks a small JSON REST API over HTTP and verified HTTPS on loopback. */
public final class RestExampleLauncher {

    private static final String HTTP_CONFIG = "/examples/web/rest-http.json";
    private static final String HTTPS_CONFIG = "/examples/web/rest-https.json";
    private static final String LOOPBACK = "127.0.0.1";
    private static final String GREETINGS = "/greetings";

    private RestExampleLauncher() {
    }

    /**
     * Runs both protocols by default. Pass {@code http} or {@code https} for one bundled
     * configuration, or {@code -c --f <path>} to load a single local JSON file.
     *
     * @param args optional protocol or configuration file arguments
     * @throws Exception if startup, a request check or cleanup fails
     */
    public static void main(String[] args) throws Exception {
        if (args.length == 0) {
            run(ExampleSupport.readConfig(HTTP_CONFIG, args));
            run(ExampleSupport.readConfig(HTTPS_CONFIG, args));
            return;
        }

        switch (args[0]) {
            case "http", "https" -> {
                String resource = args[0].equals("https") ? HTTPS_CONFIG : HTTP_CONFIG;
                run(ExampleSupport.readConfig(resource, Arrays.copyOfRange(args, 1, args.length)));
            }
            case "-c" -> run(ExampleSupport.readConfig(HTTP_CONFIG, args));
            default -> throw new IllegalArgumentException("Use http, https, or -c --f <path-to-config.json>");
        }
    }

    private static void run(JsonObject settings) throws Exception {
        JsonObject endpointSettings = Objects.requireNonNull(settings.getJsonObject("endPointConfig"),
                "Set endPointConfig in the REST example settings");
        HttpServerConfig endpoint = HttpServerConfig.of(endpointSettings);
        if (!LOOPBACK.equals(endpoint.getHost())) {
            throw new IllegalArgumentException("Set endPointConfig.host to 127.0.0.1 for this example");
        }
        endpoint.setRootPath(HttpRouteMatcher.path(endpoint.getRootPath()));

        try (LoopbackTls tls = endpoint.isSsl() ? LoopbackTls.create() : null) {
            var clientConfig = new HttpClientConfig();
            clientConfig.setConnectTimeout(3_000);
            clientConfig.setResponseTimeout(5_000);
            if (tls != null) {
                endpoint.setSslConfiguration(tls.serverConfig());
                tls.configureClient(clientConfig);
            }

            var app = new GreetingApplication(settings.getString("name"));
            app.setEndPointConfig(endpoint);
            try {
                ExampleSupport.deploy(app);

                String root = endpoint.getRootPath();
                String path = root.equals("/") ? GREETINGS : root + GREETINGS;
                int port = endpoint.getPort();
                System.out.printf("REST listening on %s://%s:%d%s%n",
                        endpoint.isSsl() ? "https" : "http", LOOPBACK, port, path);
                checkRoutes(app, clientConfig, port, path);
            } finally {
                stop(app);
            }
        }
    }

    private static void postGreeting(HttpRoutingContext context) {
        try {
            String text = context.getBody() == null ? "" : context.getBodyAsString();
            var body = new JsonObject(text).toMap();
            if (body == null) {
                throw new JsonDecodeException("Expected a JSON object");
            }
            greet(context, body.get("name") instanceof String name ? name : null, HttpResponseStatus.CREATED);
        } catch (JsonDecodeException invalidJson) {
            HttpUtil.endResponse(context.response(), HttpResponseStatus.BAD_REQUEST,
                    new JsonObject().put("error", "Expected a JSON object"));
        }
    }

    private static void greet(HttpRoutingContext context, String name, HttpResponseStatus success) {
        if (name == null || name.isBlank()) {
            HttpUtil.endResponse(context.response(), HttpResponseStatus.BAD_REQUEST,
                    new JsonObject().put("error", "A name is required"));
            return;
        }
        HttpUtil.endResponse(context.response(), success, new JsonObject().put("message", "Hello, " + name + "!"));
    }

    private static void checkRoutes(RestAPIApplication app, HttpClientConfig config, int port, String path)
            throws Exception {
        // A shared single-threaded event loop lets us attach the body handler before any response arrives.
        var client = new HttpClient(app, config, app.getWorkerEventLoopGroup());
        try {
            HttpClientRequest get = client.get(port, LOOPBACK, path);
            get.params().put("name", "Demo Reader");
            check(client, get, HttpResponseStatus.OK, "message", "Hello, Demo Reader!");

            HttpClientRequest post = client.post(port, LOOPBACK, path, new JsonObject().put("name", "Grace Hopper"));
            check(client, post, HttpResponseStatus.CREATED, "message", "Hello, Grace Hopper!");

            HttpClientRequest missingName = client.post(port, LOOPBACK, path, new JsonObject());
            check(client, missingName, HttpResponseStatus.BAD_REQUEST, "error", "A name is required");
        } finally {
            client.close();
        }
    }

    private static void check(HttpClient client, HttpClientRequest request, HttpResponseStatus expectedStatus,
            String key, String expectedValue) throws Exception {
        request.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        Reply reply = ExampleSupport.await(done -> client.getEventLoopGroup().execute(() ->
                request.go().onComplete(received -> {
                    if (received.failed()) {
                        done.handle(Future.failedFuture(received.cause()));
                        return;
                    }
                    var response = received.result();
                    var ssl = response.getChannelContext().pipeline().get(SslHandler.class);
                    String tlsProtocol = ssl == null ? null : ssl.engine().getSession().getProtocol();
                    response.bodyHandler(new DefaultHttpResponseBodyHandler() {
                        @Override
                        public void handle(Buffer body) {
                            try {
                                done.handle(Future.succeededFuture(
                                        new Reply(response.status(), body.toString(), tlsProtocol)));
                            } finally {
                                body.release();
                            }
                        }
                    });
                })));

        String description = request.method() + " " + request.uri();
        if (reply.status().code() != expectedStatus.code()) {
            throw new IllegalStateException(description + " returned " + reply.status() + " with " + reply.body());
        }
        if (!expectedValue.equals(new JsonObject(reply.body()).getString(key))) {
            throw new IllegalStateException(description + " returned an unexpected body " + reply.body());
        }
        if (client.getConfig().isSsl() != (reply.tlsProtocol() != null)) {
            throw new IllegalStateException(description + " used the wrong transport");
        }

        String transport = reply.tlsProtocol() == null ? "HTTP" : "HTTPS (" + reply.tlsProtocol() + ")";
        System.out.printf("%s %s -> %s %s%n", transport, description, reply.status(), reply.body());
    }

    private static void stop(RestAPIApplication app) throws Exception {
        try {
            if (app.webServer() != null) {
                var server = app.webServer();
                ExampleSupport.await(server.stopGracefully());
                server.getWorkerGroup().terminationFuture().get(10, TimeUnit.SECONDS);
            }
        } finally {
            ExampleSupport.shutdown(app);
        }
    }

    /**
     * Registers the sample greeting routes.
     */
    private static final class GreetingApplication extends RestAPIApplication {

        private static final long serialVersionUID = 1L;

        private GreetingApplication(String name) {
            super(name, ExampleSupport.appRookConfig());
        }

        @Override
        protected void configureRoutes() throws IOException {
            super.configureRoutes();
            var getDoc = ChannelDocument.builder("Get a greeting")
                    .tag("greetings")
                    .input(in -> in.parameter(QUERY, "name", String.class, true, "Name to greet"))
                    .response("200", "Greeting returned", out -> out.payload(
                            "application/json", GreetingResponse.class, true, "{\"message\":\"Hello, Demo Reader!\"}"))
                    .response("400", "Name is required", out -> out.payload(
                            "application/json", GreetingError.class, true, "{\"error\":\"A name is required\"}"))
                    .build();
            getRouter().route(HttpMethod.GET, GREETINGS).document(getDoc).handler(context ->
                    greet(context, context.request().getParam("name"), HttpResponseStatus.OK));

            var postDoc = ChannelDocument.builder("Create a greeting")
                    .tag("greetings")
                    .input(in -> in.payload(
                            "application/json", GreetingRequest.class, true, "{\"name\":\"Grace Hopper\"}"))
                    .response("201", "Greeting created", out -> out.payload(
                            "application/json", GreetingResponse.class, true, "{\"message\":\"Hello, Grace Hopper!\"}"))
                    .response("400", "Invalid JSON or missing name", out -> out.payload(
                            "application/json", GreetingError.class, true, "{\"error\":\"Expected a JSON object\"}"))
                    .exception(JsonDecodeException.class, "400", "The request body cannot be decoded as a JSON object")
                    .build();
            getRouter().route(HttpMethod.POST, GREETINGS).document(postDoc).handler(RestExampleLauncher::postGreeting);
        }
    }

    /**
     * Holds the input accepted by the sample greeting route.
     */
    private record GreetingRequest(String name) {}
    /**
     * Holds the successful greeting returned by the sample route.
     */
    private record GreetingResponse(String message) {}
    /**
     * Holds the validation detail for a rejected greeting request.
     */
    private record GreetingError(String error) {}

    /**
     * Records the status and response body from an example HTTP request.
     */
    private record Reply(HttpResponseStatus status, String body, String tlsProtocol) {
    }
}
