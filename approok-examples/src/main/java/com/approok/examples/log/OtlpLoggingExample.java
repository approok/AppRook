package com.approok.examples.log;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

import com.approok.cache.QueueCache;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.EventBusLogOutputConfig;
import com.approok.core.log.EventBusLogOutputProvider;
import com.approok.core.log.Log;
import com.approok.core.log.Logger;
import com.approok.core.type.LogLevel;
import com.approok.examples.support.ExampleSupport;
import com.approok.log.LogExportRecord;
import com.approok.log.LoggerApplication;
import com.approok.log.LoggerApplicationSpi;
import com.approok.log.config.LoggerConfig;
import com.approok.log.store.LogStoreProvider;
import com.approok.provider.core.DataSourceProvider;
import com.approok.web.HttpUtil;
import com.approok.web.config.HttpServerConfig;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Sends a local HTTP request through the AppRook EventBus logger and Log Service. */
public final class OtlpLoggingExample {
    private static final String MESSAGE = "Started the invoice import";
    private static final String ORIGINAL_MESSAGE = MESSAGE + " customerEmail=customer@example.test";
    private static final String TRACKING_ID = "invoice-import-example";

    private OtlpLoggingExample() {}

    /**
     * Runs with the bundled JSON or a replacement selected with {@code -c --f <path>}.
     *
     * @param args the command-line arguments
     * @throws Exception if the example cannot initialize or flush the logger
     */
    public static void main(String[] args) throws Exception {
        var settings = ExampleSupport.readConfig("/examples/log/logging-otlp.json", args);
        var loggerConfig = LoggerConfig.of(settings.getJsonObject("loggerConfig"));
        var endpoint = HttpServerConfig.of(settings.getJsonObject("endPointConfig"));
        if (!"127.0.0.1".equals(endpoint.getHost()) || endpoint.isSsl() || !"/log".equals(endpoint.getRootPath())) {
            throw new IllegalArgumentException("This standalone example uses HTTP on 127.0.0.1 under /log");
        }
        String policyName = settings.getString("exportPolicy");
        var policy = policyName == null ? null : InvoiceExportPolicy.valueOf(policyName);
        String originalMessage = policy == null ? MESSAGE : ORIGINAL_MESSAGE;
        var app = new InvoiceLogService(loggerConfig, originalMessage);
        if (policy != null) app.setLoggerApplicationSpi(policy);
        app.setEndPointConfig(endpoint);
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
            ExampleSupport.deploy(app);
            String baseUrl = "http://127.0.0.1:" + endpoint.getPort() + "/log";
            var request = HttpRequest.newBuilder(URI.create(baseUrl + "/emit")).timeout(Duration.ofSeconds(2));
            String traceparent = settings.getString("traceparent");
            if (traceparent != null) request.header("traceparent", traceparent);
            get(client, request.build());
            System.out.println("GET /log/emit -> HTTP 200");
            if (loggerConfig.getOtlp() != null) {
                System.out.println(awaitExport(app));
            }

            var query = HttpRequest.newBuilder(URI.create(baseUrl + "/allLogs?cached=true&trackingId=" + TRACKING_ID))
                    .timeout(Duration.ofSeconds(2)).build();
            var records = new JsonArray(get(client, query));
            if (records.size() != 1 || !originalMessage.equals(records.getJsonObject(0).getString("message"))) {
                throw new IllegalStateException("The locally cached AppRook log could not be retrieved");
            }
            System.out.println("GET /log/allLogs -> HTTP 200, original message verified");
        } finally {
            try {
                if (app.webServer() != null) {
                    ExampleSupport.await(app.webServer().stopGracefully());
                    app.webServer().getWorkerGroup().terminationFuture().get(10, TimeUnit.SECONDS);
                }
            } finally {
                ExampleSupport.shutdown(app);
            }
        }
    }

    private static String get(HttpClient client, HttpRequest request) throws IOException, InterruptedException {
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException(request.uri() + " returned HTTP " + response.statusCode());
        }
        return response.body();
    }

    private static LoggerApplication.OtlpLogExportStats awaitExport(LoggerApplication app) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            var stats = app.getOtlpLogExportStats();
            if (stats.accepted() + stats.dropped() > 0) return stats;
            Thread.sleep(20);
        }
        throw new IllegalStateException("Timed out waiting for the export result");
    }

    /**
     * Emits sample invoice logs for the OTLP example.
     */
    private static final class InvoiceLogService extends LoggerApplication {
        private final Logger producer;
        private final String message;

        InvoiceLogService(LoggerConfig config, String message) {
            super("approok-otlp-log-example", ExampleSupport.appRookConfig());
            this.message = message;
            setLoggerConfig(config);
            var output = new EventBusLogOutputConfig(config.getAnnounceAddress());
            producer = Logger.create().addLogOutputProvider(new EventBusLogOutputProvider(this, output));
        }

        @Override
        protected void configureRoutes() throws IOException {
            super.configureRoutes();
            getRouter().route(HttpMethod.GET, "/emit").handler(context -> {
                var log = new Log(LogLevel.INFO, message);
                log.setTrackingId(TRACKING_ID);
                log.setTraceparent(context.request().getHeader("traceparent"));
                producer.log(log);
                HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, "Log emitted");
            });
        }
    }

    /**
     * Selects which sample invoice events the example exports.
     */
    private enum InvoiceExportPolicy implements LoggerApplicationSpi {
        REWRITE, REJECT;

        @Override
        public boolean beforeExport(LogExportRecord record) {
            if (!ORIGINAL_MESSAGE.equals(record.message())) return true;
            if (this == REJECT) return false;

            record.setMessage(MESSAGE);
            return true;
        }

        @Override
        public void logCaught(Log log, Handler<Boolean> admit) {
            admit.handle(true);
        }

        @Override
        public void beforePushLogs(QueueCache<JsonObject> cache, Handler<Boolean> persist) {
            persist.handle(true);
        }

        @Override
        public void initLogStoreProvider(Handler<AsyncResult<LogStoreProvider>> handler) {
            handler.handle(Future.succeededFuture(null));
        }

        @Override
        public void dataProviderInitialized(DataSourceProvider provider) {}

        @Override
        public void dataProviderInitializingException(Throwable cause) {}
    }
}
