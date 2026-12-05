package com.approok.rabbitmq;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.eventbus.EventBus;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.ConnectionFactory;
import com.rabbitmq.client.GetResponse;

/** Run explicitly with -Dtest=RabbitMqInvoiceIT against a real local RabbitMQ broker. */
class RabbitMqInvoiceIT {
    private final String host = env("RABBITMQ_TEST_HOST", "127.0.0.1");
    private final int port = Integer.parseInt(env("RABBITMQ_TEST_PORT", "5672"));
    private final String user = env("RABBITMQ_TEST_USER", "guest");
    private final String password = env("RABBITMQ_TEST_PASSWORD", "guest");
    private final String exchange = "approok.it." + UUID.randomUUID();
    private final String queue = exchange + ".invoices";
    private final String deadQueue = exchange + ".failed";

    private Connection broker;
    private Channel control;
    private EventBusApplication app;
    private RabbitMqClient client;

    @BeforeEach
    void prepare() throws Exception {
        var factory = new ConnectionFactory();
        factory.setHost(host);
        factory.setPort(port);
        factory.setUsername(user);
        factory.setPassword(password);
        factory.setAutomaticRecoveryEnabled(false);
        broker = factory.newConnection("approok-rabbitmq-integration-fixture");
        control = broker.createChannel();
        control.exchangeDeclare(exchange, "direct", true);
        control.queueDeclare(deadQueue, true, false, false, Map.of());
        control.queueDeclare(queue, true, false, false,
                Map.of("x-dead-letter-exchange", "", "x-dead-letter-routing-key", deadQueue));
        control.queueBind(queue, exchange, "invoice");

        var settings = AppRookConfig.defaultConfig();
        settings.setContextThreadCount(1);
        settings.setWorkerThreadCount(2);
        app = new EventBusApplication("rabbitmq-invoice-it", settings);
    }

    @AfterEach
    void cleanup() throws Exception {
        try {
            if (client != null) {
                await(client.closeAsync());
            }
        } finally {
            try {
                if (app != null) {
                    var contextLoop = app.getContextEventLoopGroup().shutdownGracefully(0, 5, TimeUnit.SECONDS);
                    var workerLoop = app.getWorkerEventLoopGroup().shutdownGracefully(0, 5, TimeUnit.SECONDS);
                    contextLoop.get(5, TimeUnit.SECONDS);
                    workerLoop.get(5, TimeUnit.SECONDS);
                }
            } finally {
                if (broker != null) {
                    try (var connection = broker) {
                        if (control != null && control.isOpen()) {
                            control.queueDelete(queue);
                            control.queueDelete(deadQueue);
                            control.exchangeDelete(exchange);
                        }
                    }
                }
            }
        }
    }

    @Test
    void confirmsRoutedPersistentInvoiceAndReturnsUnroutableInvoiceWithTheSameId() throws Exception {
        start(config(host, port).build());
        var message = invoice("invoice-confirmed");
        var routed = client.publish("invoices", message);
        var unrouted = client.publish("unroutable", message);
        assertEquals(message.messageId(), await(routed).messageId());
        var failed = assertThrows(ExecutionException.class, () -> await(unrouted));
        assertEquals(RabbitMqPublishException.Reason.UNROUTABLE,
                assertInstanceOf(RabbitMqPublishException.class, failed.getCause()).reason());

        var delivery = awaitMessage(queue);
        assertEquals(message.messageId(), delivery.getProps().getMessageId());
        assertEquals(2, delivery.getProps().getDeliveryMode());
        assertEquals("application/json", delivery.getProps().getContentType());
    }

    @Test
    void acknowledgesCompletedInvoiceAndDeadLettersFailedInvoice() throws Exception {
        start(config(host, port).build());
        var succeeded = new CompletableFuture<RabbitMqDelivery>();
        var subscription = await(client.subscribe("worker", delivery -> {
            if ("invoice-invalid".equals(delivery.messageId())) {
                return Future.failedFuture("Invalid invoice");
            }
            succeeded.complete(delivery);
            return Future.succeededFuture();
        }));
        await(client.publish("invoices", invoice("invoice-valid")));
        await(client.publish("invoices", invoice("invoice-invalid")));

        var delivery = succeeded.get(10, TimeUnit.SECONDS);
        assertEquals("invoice-valid", delivery.bodyAsJson().getString("invoiceId"));
        assertFalse(delivery.redelivered());
        assertFalse(delivery.headers().containsKey("x-approok-publish-token"));
        assertEquals("invoice-invalid", awaitMessage(deadQueue).getProps().getMessageId());
        await(subscription.cancel());
        assertEquals(0, control.queueDeclarePassive(queue).getMessageCount());
    }

    @Test
    void recoversSubscriptionAndRedeliversAfterTcpDisconnect() throws Exception {
        try (var relay = new BrokerRelay(host, port)) {
            start(config("127.0.0.1", relay.port()).recoveryIntervalMillis(750).shutdownTimeoutMillis(250).build());
            var deliveryCount = new AtomicInteger();
            var first = new CompletableFuture<RabbitMqDelivery>();
            var second = new CompletableFuture<RabbitMqDelivery>();
            var pendingBeforeDisconnect = Promise.<Void>promise();
            var pendingAfterRecovery = Promise.<Void>promise();
            await(client.subscribe("worker", delivery -> {
                if (deliveryCount.incrementAndGet() == 1) {
                    first.complete(delivery);
                    return pendingBeforeDisconnect.future();
                }
                second.complete(delivery);
                return pendingAfterRecovery.future();
            }));
            await(client.publish("invoices", invoice("invoice-recovered")));
            assertFalse(first.get(10, TimeUnit.SECONDS).redelivered());

            relay.dropConnections();
            awaitCondition(() -> !client.isReady());
            awaitCondition(client::isReady);

            // The old handler remains unresolved while the new channel dispatches the invoice.
            var replayed = second.get(10, TimeUnit.SECONDS);
            assertEquals("invoice-recovered", replayed.messageId());
            assertTrue(replayed.redelivered());

            pendingBeforeDisconnect.complete();
            await(client.closeAsync());
            var stillUnsettled = awaitMessage(queue);
            assertEquals("invoice-recovered", stillUnsettled.getProps().getMessageId());
            assertTrue(stillUnsettled.getEnvelope().isRedeliver());
        }
    }

    @Test
    void requeuesRunningInvoiceWhenBrokerRepliesArePausedDuringShutdown() throws Exception {
        try (var relay = new BrokerRelay(host, port)) {
            start(config("127.0.0.1", relay.port())
                    .connectTimeoutMillis(5000).shutdownTimeoutMillis(250).build());
            var active = new CompletableFuture<RabbitMqDelivery>();
            var pending = Promise.<Void>promise();
            await(client.subscribe("worker", delivery -> {
                active.complete(delivery);
                return pending.future();
            }));
            await(client.publish("invoices", invoice("invoice-interrupted")));
            assertFalse(active.get(10, TimeUnit.SECONDS).redelivered());

            relay.pauseReplies();
            long started = System.nanoTime();
            await(client.closeAsync());
            assertTrue(System.nanoTime() - started < Duration.ofSeconds(2).toNanos(),
                    "Shutdown waited for the broker RPC timeout instead of using its drain budget");
            var replayed = awaitMessage(queue);
            assertEquals("invoice-interrupted", replayed.getProps().getMessageId());
            assertTrue(replayed.getEnvelope().isRedeliver());
        }
    }

    @Test
    void boundsPendingConfirmsAndReportsUnknownWhenConfirmTimesOut() throws Exception {
        try (var relay = new BrokerRelay(host, port)) {
            start(config("127.0.0.1", relay.port()).maxPendingConfirms(1).publishTimeoutMillis(1000).build());
            relay.pauseReplies();

            var pending = client.publish("invoices", invoice("invoice-confirm-delayed"));
            var rejected = assertThrows(ExecutionException.class,
                    () -> await(client.publish("invoices", invoice("invoice-overloaded"))));
            assertEquals(RabbitMqPublishException.Reason.OVERLOADED,
                    assertInstanceOf(RabbitMqPublishException.class, rejected.getCause()).reason());
            assertEquals("invoice-confirm-delayed", awaitMessage(queue).getProps().getMessageId());
            var timedOut = assertThrows(ExecutionException.class, () -> await(pending));
            assertEquals(RabbitMqPublishException.Reason.UNKNOWN,
                    assertInstanceOf(RabbitMqPublishException.class, timedOut.getCause()).reason());

            relay.resumeReplies();
            assertEquals("invoice-after-confirm-timeout",
                    await(client.publish("invoices", invoice("invoice-after-confirm-timeout"))).messageId());
            await(client.closeAsync());
        }
    }

    @Test
    void reportsInvalidCredentialsAsStartupFailure() {
        var options = config(host, port).credentials(user, "invalid-" + UUID.randomUUID()).build();
        client = RabbitMqClient.create(app, options);
        assertThrows(ExecutionException.class, () -> await(client.start()));
        assertFalse(client.isReady());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "RABBITMQ_TEST_TLS_PORT", matches = "[0-9]+")
    void verifiesTlsHostnameAndConfirmsOverVerifiedTls() throws Exception {
        int tlsPort = Integer.parseInt(System.getenv("RABBITMQ_TEST_TLS_PORT"));
        var ca = Path.of(System.getenv("RABBITMQ_TEST_TLS_CA"));
        var wrongHost = RabbitMqClient.create(app, config("127.0.0.1", tlsPort).tls(true).caFile(ca).build());
        try {
            assertThrows(ExecutionException.class, () -> await(wrongHost.start()));
        } finally {
            await(wrongHost.closeAsync());
        }
        start(config("localhost", tlsPort).tls(true).caFile(ca).build());
        var receipt = await(client.publish("invoices", invoice("invoice-tls")));
        assertEquals("invoice-tls", receipt.messageId());
        assertEquals("invoice-tls", awaitMessage(queue).getProps().getMessageId());
    }

    @Test
    void bridgesInvoiceSubmissionAndNotifiesOnlyAfterWorkCompletes() throws Exception {
        start(config(host, port).build());
        var bus = deployedEventBus();
        var handling = new CompletableFuture<RabbitMqDelivery>();
        var notification = new CompletableFuture<JsonObject>();
        var notices = new AtomicInteger();
        var finished = Promise.<JsonObject>promise();
        String submit = "testing.finance.invoice.submit";
        String processed = "testing.finance.invoice.processed";
        var bridgeConfig = new JsonObject("""
                {
                  "publish": {
                    "testing.finance.invoice.submit": {"publisher":"invoices","messageIdField":"invoiceId"},
                    "testing.finance.invoice.unroutable": {"publisher":"unroutable","messageIdField":"invoiceId"}
                  },
                  "notify": {"worker":"testing.finance.invoice.processed"}
                }
                """);
        try (var observer = bus.consumerExclusive(processed, message -> {
            notices.incrementAndGet();
            notification.complete(eventBody(message));
        })) {
            var bridge = await(RabbitMqEventBusBridge.start(client, bridgeConfig, Map.of("worker", delivery -> {
                if ("invoice-dead".equals(delivery.messageId())) {
                    return Future.failedFuture("Invalid invoice");
                }
                handling.complete(delivery);
                return finished.future();
            })));
            try {
                var receipt = request(bus, submit, new JsonObject().put("invoiceId", "invoice-bridge"));
                assertTrue(receipt.succeeded());
                assertEquals("invoice-bridge", eventBody(receipt).getString("messageId"));
                assertEquals("invoice-bridge", handling.get(10, TimeUnit.SECONDS).messageId());
                assertFalse(notification.isDone(), "Broker confirm must arrive before the pending job completes");

                finished.complete(new JsonObject().put("invoiceId", "invoice-bridge").put("status", "processed"));
                var notice = notification.get(10, TimeUnit.SECONDS);
                assertEquals("invoice-bridge", notice.getString("messageId"));
                assertEquals("processed", notice.getJsonObject("result").getString("status"));

                var unroutable = request(bus, "testing.finance.invoice.unroutable",
                        new JsonObject().put("invoiceId", "invoice-no-binding"));
                assertTrue(unroutable.failed());
                assertTrue(unroutable.cause().getMessage().contains("UNROUTABLE"));
                assertTrue(request(bus, submit, new JsonObject()).failed());
                assertTrue(request(bus, submit, notice.put("invoiceId", "invoice-loop")).failed());

                assertTrue(request(bus, submit, new JsonObject().put("invoiceId", "invoice-dead")).succeeded());
                assertEquals("invoice-dead", awaitMessage(deadQueue).getProps().getMessageId());
            } finally {
                await(bridge.closeAsync());
            }
            assertEquals(1, notices.get());
            assertFalse(bus.getLocalConsumers().containTopic(submit));
            assertTrue(bus.getLocalConsumers().containTopic(processed));
        }
        assertEquals("invoice-direct", await(client.publish("invoices", invoice("invoice-direct"))).messageId());
        assertEquals("invoice-direct", awaitMessage(queue).getProps().getMessageId());
    }

    @Test
    void failedBridgeStartupRollsBackOwnedEventBusAndBrokerRoutes() throws Exception {
        start(config(host, port).subscription("missingQueue", queue + ".absent", 4, 1).build());
        var bus = deployedEventBus();
        var bridgeConfig = new JsonObject("""
                {
                  "publish": {"invoice.submit": {"publisher":"invoices"}},
                  "notify": {"worker":"invoice.processed", "missingQueue":"invoice.other"}
                }
                """);
        assertThrows(ExecutionException.class, () -> await(RabbitMqEventBusBridge.start(client, bridgeConfig,
                Map.of("worker", ignored -> Future.succeededFuture(null),
                        "missingQueue", ignored -> Future.succeededFuture(null)))));
        assertFalse(bus.getLocalConsumers().containTopic("invoice.submit"));
        var recovered = await(client.subscribe("worker", ignored -> Future.succeededFuture()));
        await(recovered.cancel());
    }

    @Test
    void bridgeReservesRequestAddressWithoutOverwritingExistingHandlers() throws Exception {
        start(config(host, port).build());
        var bus = deployedEventBus();
        var route = new JsonObject("""
                {"publish":{"invoice.submit":{"publisher":"invoices"}}}
                """);
        var previous = bus.consumerExclusive("invoice.submit", request -> request.replySuccess(new JsonObject()));
        try {
            assertThrows(ExecutionException.class, () -> await(RabbitMqEventBusBridge.start(client, route, Map.of())));
            assertTrue(request(bus, "invoice.submit", new JsonObject()).succeeded());
        } finally {
            previous.close();
        }
        var bridge = await(RabbitMqEventBusBridge.start(client, route, Map.of()));
        try {
            assertThrows(IllegalStateException.class, () -> bus.consumer("invoice.submit", ignored -> {}));
        } finally {
            await(bridge.closeAsync());
        }
        try (var replacement = bus.consumerExclusive("invoice.submit",
                request -> request.replySuccess(new JsonObject().put("replacement", true)))) {
            previous.close();
            assertTrue(eventBody(request(bus, "invoice.submit", new JsonObject())).getBoolean("replacement", false));
        }
    }

    private EventBus deployedEventBus() throws Exception {
        app.setClusterConfig(new ClusterConfig("local"));
        app.setClustered(false);
        var ready = Promise.<AppRookApplication>promise();
        app.<AppRookApplication>deploy(outcome -> {
            if (outcome.succeeded()) {
                ready.tryComplete(outcome.result());
            } else {
                ready.tryFail(outcome.cause());
            }
        });
        return await(ready.future()).eventBus();
    }

    private static EventBusMessage request(EventBus bus, String address, JsonObject message) throws Exception {
        var result = new CompletableFuture<EventBusMessage>();
        bus.requestNoneQueue(address, message, result::complete);
        return result.get(10, TimeUnit.SECONDS);
    }

    private static JsonObject eventBody(EventBusMessage message) {
        var payload = message.getMessageBody();
        try {
            return new JsonObject(payload.toString());
        } finally {
            payload.release();
        }
    }

    private RabbitMqConfig.Builder config(String endpoint, int endpointPort) {
        return RabbitMqConfig.builder().host(endpoint).port(endpointPort).credentials(user, password)
                .publisher("invoices", exchange, "invoice")
                .publisher("unroutable", exchange, "unbound")
                .subscription("worker", queue, 4, 1);
    }

    private void start(RabbitMqConfig config) throws Exception {
        client = RabbitMqClient.create(app, config);
        await(client.start());
    }

    private static RabbitMqMessage invoice(String id) {
        return RabbitMqMessage.json(id, new JsonObject().put("invoiceId", id).put("amountCents", 1500));
    }

    private GetResponse awaitMessage(String name) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        GetResponse result;
        do {
            result = control.basicGet(name, true);
            if (result == null) {
                Thread.sleep(20);
            }
        } while (result == null && System.nanoTime() < deadline);
        assertNotNull(result, "Expected a message in " + name);
        return result;
    }

    private static void awaitCondition(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "Expected RabbitMQ connection state was not reached");
    }

    private static <T> T await(Future<T> future) throws Exception {
        var observed = new CompletableFuture<T>();
        future.onSuccess(observed::complete).onFailure(observed::completeExceptionally);
        return observed.get(10, TimeUnit.SECONDS);
    }

    private static String env(String name, String fallback) {
        return System.getenv().getOrDefault(name, fallback);
    }

    private static final class BrokerRelay implements AutoCloseable {
        private final ServerSocket local;
        private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
        private volatile CompletableFuture<Void> replies = CompletableFuture.completedFuture(null);

        private BrokerRelay(String host, int port) throws IOException {
            local = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
            Thread.startVirtualThread(() -> {
                while (!local.isClosed()) {
                    try {
                        var appSocket = local.accept();
                        sockets.add(appSocket);
                        var rabbitSocket = new Socket(host, port);
                        sockets.add(rabbitSocket);
                        Thread.startVirtualThread(() -> copy(appSocket, rabbitSocket, false));
                        Thread.startVirtualThread(() -> copy(rabbitSocket, appSocket, true));
                    } catch (IOException failure) {
                        dropConnections();
                    }
                }
            });
        }

        int port() {
            return local.getLocalPort();
        }

        void dropConnections() {
            sockets.forEach(this::closeSocket);
        }

        void pauseReplies() {
            replies = new CompletableFuture<>();
        }

        void resumeReplies() {
            replies.complete(null);
        }

        private void copy(Socket source, Socket target, boolean fromBroker) {
            try {
                var input = source.getInputStream();
                var output = target.getOutputStream();
                byte[] buffer = new byte[8192];
                for (int count; (count = input.read(buffer)) != -1;) {
                    if (fromBroker) {
                        replies.join();
                    }
                    output.write(buffer, 0, count);
                }
            } catch (IOException ignored) {
                // Forced disconnect closes the relay sockets.
            } finally {
                closeSocket(source);
                closeSocket(target);
            }
        }

        private void closeSocket(Socket socket) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // The peer may already have closed this socket.
            } finally {
                sockets.remove(socket);
            }
        }

        @Override
        public void close() throws IOException {
            local.close();
            dropConnections();
            resumeReplies();
        }
    }
}
