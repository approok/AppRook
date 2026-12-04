package com.approok.examples.rabbitmq;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.approok.app.AbstractApplication;
import com.approok.app.ApplicationInitializer;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.approok.rabbitmq.RabbitMqClient;
import com.approok.rabbitmq.RabbitMqConfig;
import com.approok.rabbitmq.RabbitMqEventBusBridge;

/** Submits an invoice through EventBus and waits for its processing notice from a real broker worker. */
public final class RabbitMqInvoiceExample {
    private static final String CONFIG = "/examples/rabbitmq/invoice.json";

    private RabbitMqInvoiceExample() {}

    public static void main(String[] args) throws Exception {
        var json = readConfig(args);
        var settings = rabbitSettings(json);
        if (!settings.containsKey("eventBusBridge")) {
            // Configurations saved before the bridge keep their broker and queue settings.
            var defaults = rabbitSettings(readConfig(new String[0]));
            settings.put("eventBusBridge", defaults.getJsonObject("eventBusBridge"));
        }
        var bridgeConfig = settings.getJsonObject("eventBusBridge");
        var publishAddresses = bridgeConfig.getJsonObject("publish").fieldNames();
        if (publishAddresses.size() != 1) {
            throw new IllegalArgumentException("The invoice example expects one EventBus publish address");
        }
        String submit = publishAddresses.getFirst();
        String processed = bridgeConfig.getJsonObject("notify").getString("invoiceWorker");

        try (var runtime = new InvoiceRuntime(json)) {
            var app = runtime.start();
            var rabbit = RabbitMqClient.create(app, RabbitMqConfig.of(app.appConfig().getJsonObject("rabbitmq")));
            try {
                await(rabbit.start());
                String jobId = "invoice-" + UUID.randomUUID();
                var received = new CompletableFuture<JsonObject>();
                try (var observer = app.eventBus().consumerExclusive(processed, message -> {
                    var notice = bodyOf(message);
                    if (jobId.equals(notice.getString("messageId"))) {
                        received.complete(notice.getJsonObject("result"));
                    }
                })) {
                    Set<String> processedIds = ConcurrentHashMap.newKeySet();
                    var bridge = await(RabbitMqEventBusBridge.start(rabbit, bridgeConfig,
                            Map.of("invoiceWorker", delivery -> {
                                var invoice = delivery.bodyAsJson();
                                if (delivery.messageId() == null || !delivery.messageId().equals(invoice.getString("invoiceId"))
                                        || invoice.getInteger("amountCents", 0) <= 0) {
                                    return Future.failedFuture("Invalid invoice job");
                                }
                                if (!processedIds.add(delivery.messageId())) {
                                    return Future.succeededFuture(null);
                                }
                                return Future.succeededFuture(invoice.put("status", "processed"));
                            })));
                    try {
                        int amountCents = 1500;
                        var invoice = new JsonObject().put("invoiceId", jobId).put("amountCents", amountCents);
                        var receipt = RabbitMqInvoiceExample.<JsonObject>await(done -> app.eventBus().requestNoneQueue(submit, invoice,
                                reply -> done.handle(reply.succeeded()
                                        ? Future.succeededFuture(bodyOf(reply)) : Future.failedFuture(reply.cause()))));
                        if (!jobId.equals(receipt.getString("messageId"))) {
                            throw new IllegalStateException("Unexpected broker receipt");
                        }
                        System.out.println("EventBus " + submit + " confirmed RabbitMQ invoice " + jobId);

                        var result = received.get(10, TimeUnit.SECONDS);
                        if (!jobId.equals(result.getString("invoiceId"))
                                || result.getInteger("amountCents") != amountCents
                                || !"processed".equals(result.getString("status"))) {
                            throw new IllegalStateException("Unexpected invoice notification");
                        }
                        System.out.println("EventBus " + processed + " received processed invoice " + jobId);
                    } finally {
                        await(bridge.closeAsync());
                    }
                }
            } finally {
                await(rabbit.closeAsync());
            }
        }
    }

    private static JsonObject rabbitSettings(JsonObject config) {
        return config.getJsonObject("application").getJsonObject("rabbitmq");
    }

    private static JsonObject bodyOf(EventBusMessage message) {
        var payload = message.getMessageBody();
        try {
            return new JsonObject(payload.toString());
        } finally {
            payload.release();
        }
    }

    private static JsonObject readConfig(String[] args) throws IOException {
        if (args.length == 3 && "-c".equals(args[0]) && "--f".equals(args[1])) {
            return new JsonObject(Files.readString(Path.of(args[2])));
        }
        if (args.length != 0) {
            throw new IllegalArgumentException("Use no arguments or -c --f <path-to-config.json>");
        }
        try (var input = RabbitMqInvoiceExample.class.getResourceAsStream(CONFIG)) {
            if (input == null) {
                throw new IOException("Missing bundled invoice configuration");
            }
            return new JsonObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static <T> T await(Future<T> future) throws Exception {
        return await(future::onComplete);
    }

    private static <T> T await(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var result = new CompletableFuture<T>();
        operation.accept(done -> {
            if (done.succeeded()) {
                result.complete(done.result());
            } else {
                result.completeExceptionally(done.cause());
            }
        });
        return result.get(10, TimeUnit.SECONDS);
    }

    private static final class InvoiceRuntime extends AbstractApplication implements AutoCloseable {
        private final ApplicationInitializer initializer = new ApplicationInitializer(new String[0], this);
        private final Promise<WiApplication> ready = Promise.promise();

        private InvoiceRuntime(JsonObject config) throws IOException {
            if (config.containsKey("clusterConfig")) {
                throw new IllegalArgumentException("Run the invoice example as a standalone application");
            }
            initializer.setConfig(config);
        }

        private WiApplication start() throws Exception {
            initializer.init();
            return await(ready.future());
        }

        @Override
        public ApplicationInitializer getApplicationInitializer() {
            return initializer;
        }

        @Override
        public void built(WiApplication app) {
            if (app.getClusterConfig() == null) {
                app.setClusterConfig(new ClusterConfig("local"));
            }
            app.setClustered(false);
            super.built(app);
        }

        @Override
        public void deployed(WiApplication app) {
            ready.tryComplete(app);
        }

        @Override
        public void onBuildException(Throwable cause) {
            ready.tryFail(cause);
        }

        @Override
        public void stop(Handler<AsyncResult<Void>> handler) {
            Thread.startVirtualThread(() -> {
                AsyncResult<Void> outcome;
                try {
                    close();
                    outcome = Future.succeededFuture();
                } catch (Exception failure) {
                    outcome = Future.failedFuture(failure);
                }
                handler.handle(outcome);
            });
        }

        @Override
        public void close() throws Exception {
            var app = getApplication();
            if (app != null) {
                var context = app.getContextEventLoopGroup().shutdownGracefully(0, 5, TimeUnit.SECONDS);
                var worker = app.getWorkerEventLoopGroup().shutdownGracefully(0, 5, TimeUnit.SECONDS);
                context.get(5, TimeUnit.SECONDS);
                worker.get(5, TimeUnit.SECONDS);
            }
        }
    }
}
