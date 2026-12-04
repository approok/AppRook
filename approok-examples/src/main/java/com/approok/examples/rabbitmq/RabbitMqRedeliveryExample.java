package com.approok.examples.rabbitmq;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.json.JsonObject;
import com.approok.examples.support.ExampleSupport;
import com.approok.rabbitmq.RabbitMqClient;
import com.approok.rabbitmq.RabbitMqConfig;
import com.approok.rabbitmq.RabbitMqDelivery;
import com.approok.rabbitmq.RabbitMqMessage;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;

/**
 * Closes a RabbitMQ consumer connection with an unacknowledged invoice, verifies that
 * the broker redelivers the same message without adding another ledger entry, and
 * checks that a rejected invoice reaches the dead-letter queue.
 */
public final class RabbitMqRedeliveryExample {

    private static final String CONFIG = "/examples/rabbitmq/redelivery.json";
    private static final String HOST = "127.0.0.1";
    private static final String PUBLISHER = "invoices";
    private static final String WORKER = "invoiceWorker";
    private static final int AMOUNT_CENTS = 1500;
    private static final int IO_TIMEOUT_MILLIS = 5_000;

    private RabbitMqRedeliveryExample() {
    }

    /**
     * Creates two isolated queues on a local broker, exercises both delivery paths,
     * and removes the queues when the lesson finishes.
     *
     * @param args empty for bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws Exception if broker I/O, delivery verification, or cleanup fails
     */
    public static void main(String[] args) throws Exception {
        var settings = ExampleSupport.readConfig(CONFIG, args);
        int port = settings.getInteger("port", 5672);
        String virtualHost = settings.getString("virtualHost", "/");
        var factory = new ConnectionFactory();
        String user = System.getenv().getOrDefault("RABBITMQ_USER", factory.getUsername());
        String password = System.getenv().getOrDefault("RABBITMQ_PASSWORD", factory.getPassword());
        String queue = "approok-redelivery-" + UUID.randomUUID();
        String deadLetterQueue = queue + ".dlq";

        var config = RabbitMqConfig.builder().host(HOST).port(port).virtualHost(virtualHost)
                .credentials(user, password).shutdownTimeoutMillis(500)
                .publisher(PUBLISHER, "", queue).subscription(WORKER, queue, 1, 1).build();
        factory.setHost(HOST);
        factory.setPort(port);
        factory.setVirtualHost(virtualHost);
        factory.setUsername(user);
        factory.setPassword(password);
        factory.setConnectionTimeout(IO_TIMEOUT_MILLIS);
        factory.setHandshakeTimeout(IO_TIMEOUT_MILLIS);
        factory.setChannelRpcTimeout(IO_TIMEOUT_MILLIS);
        factory.setAutomaticRecoveryEnabled(false);

        try (var broker = factory.newConnection("approok-redelivery-fixture"); var control = broker.createChannel()) {
            control.queueDeclare(deadLetterQueue, false, false, false, Map.of("x-expires", 120_000));
            try (AutoCloseable deleteDeadLetters = () -> control.queueDelete(deadLetterQueue)) {
                control.queueDeclare(queue, false, false, false, Map.of(
                        "x-expires", 120_000, "x-dead-letter-exchange", "", "x-dead-letter-routing-key", deadLetterQueue));
                try (AutoCloseable deleteWork = () -> control.queueDelete(queue)) {
                    run(config, control, queue, deadLetterQueue);
                }
            }
        }
    }

    private static void run(RabbitMqConfig config, Channel control, String queue, String deadLetterQueue)
            throws Exception {
        var app = new EventBusApplication("rabbitmq-redelivery-example", ExampleSupport.appRookConfig());
        try (AutoCloseable stopRuntime = () -> ExampleSupport.shutdown(app)) {
            ExampleSupport.deploy(app);
            var replacement = RabbitMqClient.create(app, config);
            try (AutoCloseable closeReplacement = () -> ExampleSupport.await(replacement.closeAsync())) {
                ExampleSupport.await(replacement.start());
                String invoiceId = "invoice-" + UUID.randomUUID();
                String rejectedId = "invalid-" + UUID.randomUUID();
                Map<String, Integer> ledger = new ConcurrentHashMap<>();

                Attempt first = recordWithoutAck(app, config, replacement, invoiceId, ledger);
                var replay = new CompletableFuture<Attempt>();
                var subscription = ExampleSupport.await(replacement.subscribe(WORKER,
                        delivery -> record(delivery, ledger, replay, Future.succeededFuture())));
                try (AutoCloseable cancel = () -> ExampleSupport.await(subscription.cancel())) {
                    Attempt redelivery = replay.get(10, TimeUnit.SECONDS);
                    if (!first.messageId().equals(redelivery.messageId()) || !redelivery.redelivered()
                            || redelivery.inserted()) {
                        throw new IllegalStateException("Expected the same invoice to be redelivered without a second write");
                    }
                    System.out.println("Redelivery kept messageId " + redelivery.messageId() + " (redelivered=true).");
                    publish(replacement, rejectedId, 0);
                    verifyDeadLetter(awaitDeadLetter(control, deadLetterQueue), queue, rejectedId);
                    System.out.println("DLQ received " + rejectedId + " with its original body and reason rejected.");
                }

                if (!ledger.equals(Map.of(invoiceId, AMOUNT_CENTS)) || control.messageCount(queue) != 0
                        || control.messageCount(deadLetterQueue) != 0) {
                    throw new IllegalStateException("Expected one ledger entry and no remaining deliveries");
                }
            }
        }
        System.out.println("RabbitMQ redelivery and DLQ verified with exactly one invoice record.");
    }

    private static Attempt recordWithoutAck(EventBusApplication app, RabbitMqConfig config, RabbitMqClient publisher,
            String invoiceId, Map<String, Integer> ledger) throws Exception {
        var first = RabbitMqClient.create(app, config);
        try (AutoCloseable disconnect = () -> ExampleSupport.await(first.closeAsync())) {
            ExampleSupport.await(first.start());
            var recorded = new CompletableFuture<Attempt>();
            // The write completes, but this future remains pending through the connection's shutdown deadline.
            var awaitingAck = Promise.<Void>promise().future();
            ExampleSupport.await(first.subscribe(WORKER, delivery -> record(delivery, ledger, recorded, awaitingAck)));
            publish(publisher, invoiceId, AMOUNT_CENTS);
            Attempt attempt = recorded.get(10, TimeUnit.SECONDS);
            if (!invoiceId.equals(attempt.messageId()) || attempt.redelivered() || !attempt.inserted()) {
                throw new IllegalStateException("Expected the first delivery to create the invoice before ACK");
            }
            System.out.println("Recorded first delivery " + invoiceId + " before closing its unacknowledged connection.");
            return attempt;
        }
    }

    private static Future<Void> record(RabbitMqDelivery delivery, Map<String, Integer> ledger,
            CompletableFuture<Attempt> observed, Future<Void> completion) {
        try {
            var body = delivery.bodyAsJson();
            String id = delivery.messageId();
            int amount = body.getInteger("amountCents", 0);
            if (id == null || !id.equals(body.getString("invoiceId")) || amount <= 0) {
                throw new IllegalArgumentException("Invalid invoice");
            }
            // The conditional insert is the business write in this in-memory ledger.
            Integer previous = ledger.putIfAbsent(id, amount);
            if (previous != null && previous != amount) {
                throw new IllegalArgumentException("The same invoice ID has a different amount");
            }
            observed.complete(new Attempt(id, delivery.redelivered(), previous == null));
            return completion;
        } catch (RuntimeException failure) {
            observed.completeExceptionally(failure);
            return Future.failedFuture(failure);
        }
    }

    private static void publish(RabbitMqClient client, String id, int amount) throws Exception {
        var body = new JsonObject().put("invoiceId", id).put("amountCents", amount);
        var receipt = ExampleSupport.await(client.publish(PUBLISHER, RabbitMqMessage.json(id, body)));
        if (!id.equals(receipt.messageId())) {
            throw new IllegalStateException("The publisher confirm did not match the invoice ID");
        }
    }

    private static GetResponse awaitDeadLetter(Channel control, String queue) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        do {
            GetResponse delivery = control.basicGet(queue, true);
            if (delivery != null) {
                return delivery;
            }
            Thread.sleep(Duration.ofMillis(50));
        } while (System.nanoTime() - deadline < 0);
        throw new IOException("The rejected invoice did not reach the dead-letter queue");
    }

    private static void verifyDeadLetter(GetResponse delivery, String workQueue, String rejectedId) {
        var body = new JsonObject(new String(delivery.getBody(), StandardCharsets.UTF_8));
        var headers = delivery.getProps().getHeaders();
        if (!rejectedId.equals(delivery.getProps().getMessageId()) || !rejectedId.equals(body.getString("invoiceId"))
                || !Integer.valueOf(0).equals(body.getInteger("amountCents")) || headers == null
                || !"rejected".equals(Objects.toString(headers.get("x-first-death-reason")))
                || !workQueue.equals(Objects.toString(headers.get("x-first-death-queue")))) {
            throw new IllegalStateException("Expected the rejected invoice body, ID, and RabbitMQ dead-letter headers");
        }
    }

    private record Attempt(String messageId, boolean redelivered, boolean inserted) {
    }
}
