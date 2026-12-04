package com.approok.examples.observability;

import java.util.concurrent.TimeUnit;

import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.approok.examples.support.ConfiguredStandalone;
import com.approok.examples.support.ExampleSupport;
import com.approok.web.HttpUtil;
import com.approok.web.app.RestAPIApplication;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Starts a standalone HTTP application and an EventBus consumer to exercise Prometheus scraping. */
public final class PrometheusMetricsExample {
    static final String CONFIG = "/examples/observability/prometheus.json";
    static final String TOPIC = "invoices.import";

    private PrometheusMetricsExample() {}

    /**
     * Runs with the bundled config or a replacement selected with {@code -c --f <path>}.
     *
     * @param args the command-line arguments
     * @throws Exception if the example cannot start or stop the metrics endpoint
     */
    public static void main(String[] args) throws Exception {
        var config = ExampleSupport.readConfig(CONFIG, args);
        try (var launcher = new ConfiguredStandalone(config)) {
            var application = (RestAPIApplication) launcher.start();
            try {
                installInvoiceRoute(application);
                System.out.println("INVOICE_URL=http://127.0.0.1:" + application.getEndPointConfig().getPort() + "/invoices/import");
                System.out.println("Press Enter to stop the example.");
                System.in.read();
            } finally {
                stopHttp(application);
            }
        }
    }

    static void installInvoiceRoute(RestAPIApplication application) {
        application.eventBus().consumer(TOPIC, request -> {
            if (request.getBodyAsJsonObject().getBoolean("reject")) {
                request.replyFail("Invoice was rejected");
            } else {
                request.replySuccess(new JsonObject().put("imported", true));
            }
        });
        application.getRouter().route(HttpMethod.GET, "/invoices/import").handler(http -> {
            boolean reject = "true".equals(http.request().getParam("reject"));
            var request = new EventBusMessage(new JsonObject().put("reject", reject)).setTopic(TOPIC);
            application.eventBus().request(request, reply -> {
                if (reply.succeeded()) {
                    HttpUtil.endResponse(http.response(), HttpResponseStatus.OK, reply.getBodyAsJsonObject());
                } else {
                    HttpUtil.endResponse(http.response(), HttpResponseStatus.BAD_REQUEST, "Invoice was rejected");
                }
            });
        });
    }

    static void stopHttp(RestAPIApplication application) throws Exception {
        var server = application.webServer();
        if (server != null) {
            ExampleSupport.await(server.stopGracefully());
            server.getWorkerGroup().terminationFuture().get(10, TimeUnit.SECONDS);
        }
    }
}
