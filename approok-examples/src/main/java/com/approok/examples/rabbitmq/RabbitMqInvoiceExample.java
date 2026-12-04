package com.approok.examples.rabbitmq;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import com.approok.core.async.Future;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.approok.examples.support.ConfiguredStandalone;
import com.approok.examples.support.ExampleSupport;
import com.approok.rabbitmq.RabbitMqClient;
import com.approok.rabbitmq.RabbitMqConfig;
import com.approok.rabbitmq.RabbitMqEventBusBridge;

/** Submits an invoice through EventBus and waits for its processing notice from a real broker worker. */
public final class RabbitMqInvoiceExample {
    private static final String CONFIG = "/examples/rabbitmq/invoice.json";

    private RabbitMqInvoiceExample() {}

    /**
     * Starts the sample runtime, publishes one invoice, and waits for its processing notice.
     *
     * @param args the command-line arguments
     * @throws Exception if configuration, broker connection, or invoice processing fails
     */
    public static void main(String[] args) throws Exception {
        var json = ExampleSupport.readConfig(CONFIG, args);
        var settings = rabbitSettings(json);
        if (!settings.containsKey("eventBusBridge")) {
            // Configurations saved before the bridge keep their broker and queue settings.
            var defaults = rabbitSettings(ExampleSupport.readConfig(CONFIG, new String[0]));
            settings.put("eventBusBridge", defaults.getJsonObject("eventBusBridge"));
        }
        var bridgeConfig = settings.getJsonObject("eventBusBridge");
        var publishAddresses = bridgeConfig.getJsonObject("publish").fieldNames();
        if (publishAddresses.size() != 1) {
            throw new IllegalArgumentException("The invoice example expects one EventBus publish address");
        }
        String submit = publishAddresses.getFirst();
        String processed = bridgeConfig.getJsonObject("notify").getString("invoiceWorker");

        try (var runtime = new ConfiguredStandalone(json)) {
            var app = runtime.start();
            var rabbit = RabbitMqClient.create(app, RabbitMqConfig.of(app.appConfig().getJsonObject("rabbitmq")));
            try {
                ExampleSupport.await(rabbit.start());
                String jobId = "invoice-" + UUID.randomUUID();
                var received = new CompletableFuture<JsonObject>();
                try (var observer = app.eventBus().consumerExclusive(processed, message -> {
                    var notice = bodyOf(message);
                    if (jobId.equals(notice.getString("messageId"))) {
                        received.complete(notice.getJsonObject("result"));
                    }
                })) {
                    Set<String> processedIds = ConcurrentHashMap.newKeySet();
                    var bridge = ExampleSupport.await(RabbitMqEventBusBridge.start(rabbit, bridgeConfig,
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
                        var receipt = ExampleSupport.<JsonObject>await(done -> app.eventBus().requestNoneQueue(submit, invoice,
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
                        ExampleSupport.await(bridge.closeAsync());
                    }
                }
            } finally {
                ExampleSupport.await(rabbit.closeAsync());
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
}
