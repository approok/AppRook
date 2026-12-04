package com.approok.mqtt;

import static java.util.concurrent.TimeUnit.MILLISECONDS;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

import javax.net.ssl.TrustManagerFactory;

import com.hivemq.client.mqtt.MqttClientBuilderBase;
import com.hivemq.client.mqtt.MqttClientSslConfig;
import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.datatypes.MqttTopic;
import com.hivemq.client.mqtt.exceptions.MqttSessionExpiredException;
import com.hivemq.client.mqtt.lifecycle.MqttClientDisconnectedContext;
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient;
import com.hivemq.client.mqtt.mqtt3.lifecycle.Mqtt3ClientConnectedContext;
import com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient;
import com.hivemq.client.mqtt.mqtt5.exceptions.Mqtt5PubAckException;
import com.hivemq.client.mqtt.mqtt5.lifecycle.Mqtt5ClientConnectedContext;
import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5PublishResult.Mqtt5Qos1Result;

import io.reactivex.Flowable;
import io.reactivex.disposables.Disposable;
import io.reactivex.schedulers.Schedulers;

/**
 * Adapts the selected MQTT wire protocol to the client's connection and delivery operations.
 */
interface MqttTransport {
    static MqttTransport create(MqttConfig config, Events events) {
        var builder = com.hivemq.client.mqtt.MqttClient.builder();
        var ingress = new Ingress(events);
        if (config.protocolVersion() == MqttConfig.Protocol.MQTT_3_1_1) {
            var version = configure(builder.useMqttVersion3(), config, events)
                    .addConnectedListener(event -> ingress.connected(((Mqtt3ClientConnectedContext) event)
                            .getConnAck().isSessionPresent()));
            if (config.credentials() != null) {
                var auth = version.simpleAuth().username(config.credentials().username());
                if (config.credentials().password() != null) {
                    auth.password(config.credentials().password().getBytes(StandardCharsets.UTF_8));
                }
                auth.applySimpleAuth();
            }
            var client = version.buildAsync();
            ingress.register(() -> recoverableIngress(client.toRx().publishes(MqttGlobalPublishFilter.ALL, true))
                    .subscribe(publish -> events.received(publish.getTopic(), publish.getQos().getCode(),
                            publish.isRetain(), publish::getPayloadAsBytes, publish::acknowledge), events::receiveFailed));
            return new V3(client, config, ingress);
        }
        var version = configure(builder.useMqttVersion5(), config, events)
                .addConnectedListener(event -> ingress.connected(((Mqtt5ClientConnectedContext) event)
                        .getConnAck().isSessionPresent()));
        if (config.credentials() != null) {
            var auth = version.simpleAuth().username(config.credentials().username());
            if (config.credentials().password() != null) {
                auth.password(config.credentials().password().getBytes(StandardCharsets.UTF_8));
            }
            auth.applySimpleAuth();
        }
        var client = version.buildAsync();
        ingress.register(() -> recoverableIngress(client.toRx().publishes(MqttGlobalPublishFilter.ALL, true))
                .subscribe(publish -> events.received(publish.getTopic(), publish.getQos().getCode(),
                        publish.isRetain(), publish::getPayloadAsBytes, publish::acknowledge), events::receiveFailed));
        return new V5(client, config, ingress);
    }

    CompletionStage<?> connect();

    CompletionStage<MqttPublishReceipt> publish(MqttConfig.Publisher route, MqttMessage message);

    CompletionStage<?> subscribe(MqttConfig.Subscription route);

    CompletionStage<?> unsubscribe(MqttConfig.Subscription route);

    CompletableFuture<Void> disconnect();

    Ingress ingress();

    default void closeIngress() {
        ingress().close();
    }

    /**
     * Receives transport lifecycle and delivery notifications for the client.
     */
    interface Events {
        void connected(boolean sessionPresent);

        void disconnected(MqttClientDisconnectedContext event);

        void received(MqttTopic topic, int qos, boolean retained, java.util.function.Supplier<byte[]> payload,
                Runnable acknowledge);

        void receiveFailed(Throwable failure);
    }

    private static <B extends MqttClientBuilderBase<B>> B configure(B builder, MqttConfig config, Events events) {
        var transport = builder.identifier(config.clientId()).transportConfig()
                .serverHost(config.host()).serverPort(config.port())
                .socketConnectTimeout(config.connectTimeoutMillis(), MILLISECONDS)
                .mqttConnectTimeout(config.connectTimeoutMillis(), MILLISECONDS);
        if (config.tls().enabled()) {
            var tls = MqttClientSslConfig.builder().handshakeTimeout(config.connectTimeoutMillis(), MILLISECONDS);
            if (config.tls().caCertificate() != null) {
                tls.trustManagerFactory(trust(config.tls()));
            }
            transport.sslConfig(tls.build());
        }
        // Driver callbacks only hand off to AppRook. Keep lifecycle and inbound delivery ordered on the driver loop.
        return transport.applyTransportConfig().executorConfig().applicationScheduler(Schedulers.trampoline())
                .applyExecutorConfig().addDisconnectedListener(events::disconnected);
    }

    private static <T> Flowable<T> recoverableIngress(Flowable<T> publishes) {
        // Session expiry ends this flow and a new connection can subscribe again.
        // Normal completion also avoids reporting an expiry error when closing and expiry race.
        return publishes.onErrorResumeNext(failure -> failure instanceof MqttSessionExpiredException
                ? Flowable.empty() : Flowable.error(failure));
    }

    private static TrustManagerFactory trust(MqttConfig.Tls tls) {
        try (var input = Files.newInputStream(tls.caCertificate())) {
            var certificates = CertificateFactory.getInstance("X.509").generateCertificates(input);
            if (certificates.isEmpty()) {
                throw new GeneralSecurityException("MQTT CA file contains no certificates");
            }
            var trust = KeyStore.getInstance(KeyStore.getDefaultType());
            trust.load(null, null);
            int index = 0;
            for (var certificate : certificates) {
                trust.setCertificateEntry("mqtt-ca-" + index++, certificate);
            }
            var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init(trust);
            return factory;
        } catch (IOException | GeneralSecurityException failure) {
            throw new IllegalArgumentException("Could not load the MQTT CA certificate", failure);
        }
    }

    private static MqttQos qos(int value) {
        return value == 1 ? MqttQos.AT_LEAST_ONCE : MqttQos.AT_MOST_ONCE;
    }

    private static IllegalStateException rejected(String operation, int code) {
        return new IllegalStateException("MQTT broker rejected " + operation + " with reason " + code);
    }

    /**
     * Bounds incoming deliveries before passing them to the client.
     */
    final class Ingress {
        private final Events events;
        private Supplier<Disposable> subscribe;
        private Disposable subscription;
        private boolean closed;

        private Ingress(Events events) {
            this.events = events;
        }

        private void register(Supplier<Disposable> subscribe) {
            this.subscribe = subscribe;
        }

        private synchronized void start() {
            if (!closed && (subscription == null || subscription.isDisposed())) {
                subscription = subscribe.get();
            }
        }

        private void connected(boolean sessionPresent) {
            if (!sessionPresent) {
                // HiveMQ ends the global publish flow when it discards a session.
                start();
            }
            events.connected(sessionPresent);
        }


        private synchronized void close() {
            closed = true;
            if (subscription != null) {
                subscription.dispose();
                subscription = null;
            }
        }
    }

    /**
     * Adapts an MQTT 3.1.1 connection to the shared transport contract.
     */
    record V3(Mqtt3AsyncClient client, MqttConfig config, Ingress ingress) implements MqttTransport {
        @Override
        public CompletionStage<?> connect() {
            ingress.start();
            var connect = client.connectWith().keepAlive(config.keepAliveSeconds())
                    .cleanSession(config.session().clean());
            return connect.send();
        }

        @Override
        public CompletionStage<MqttPublishReceipt> publish(MqttConfig.Publisher route, MqttMessage message) {
            return client.publishWith().topic(route.topic()).qos(qos(route.qos())).retain(route.retain())
                    .payload(message.payload()).send().thenApply(sent ->
                            new MqttPublishReceipt(route.topic(), route.qos(), route.qos() == 1, OptionalInt.empty()));
        }

        @Override
        public CompletionStage<?> subscribe(MqttConfig.Subscription route) {
            return client.subscribeWith().topicFilter(route.topicFilter()).qos(qos(route.qos())).send()
                    .thenApply(ack -> {
                        var code = ack.getReturnCodes().getFirst();
                        if (code.isError()) {
                            throw rejected("SUBSCRIBE", code.getCode());
                        }
                        return ack;
                    });
        }

        @Override
        public CompletionStage<?> unsubscribe(MqttConfig.Subscription route) {
            return client.unsubscribeWith().topicFilter(route.topicFilter()).send();
        }

        @Override
        public CompletableFuture<Void> disconnect() {
            return client.disconnect();
        }
    }

    /**
     * Adapts an MQTT 5 connection to the shared transport contract.
     */
    record V5(Mqtt5AsyncClient client, MqttConfig config, Ingress ingress) implements MqttTransport {
        @Override
        public CompletionStage<?> connect() {
            ingress.start();
            var connect = client.connectWith().keepAlive(config.keepAliveSeconds())
                    .cleanStart(config.session().clean()).sessionExpiryInterval(config.session().expirySeconds())
                    .restrictions().receiveMaximum(config.limits().maxPendingDeliveries()).applyRestrictions();
            return connect.send();
        }

        @Override
        public CompletionStage<MqttPublishReceipt> publish(MqttConfig.Publisher route, MqttMessage message) {
            return client.publishWith().topic(route.topic()).qos(qos(route.qos())).retain(route.retain())
                    .payload(message.payload()).send().handle((result, failure) -> {
                        Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
                        if (cause == null) {
                            cause = result.getError().orElse(null);
                        }
                        if (cause instanceof Mqtt5PubAckException rejection) {
                            int reason = rejection.getMqttMessage().getReasonCode().getCode();
                            throw new MqttPublishException(MqttPublishException.Outcome.BROKER_REJECTED,
                                    "MQTT broker rejected PUBLISH with reason " + reason, rejection,
                                    OptionalInt.of(reason));
                        }
                        if (cause != null) {
                            throw new CompletionException(cause);
                        }
                        if (result instanceof Mqtt5Qos1Result confirmed) {
                            var code = confirmed.getPubAck().getReasonCode();
                            return new MqttPublishReceipt(route.topic(), 1, true, OptionalInt.of(code.getCode()));
                        }
                        return new MqttPublishReceipt(route.topic(), 0, false, OptionalInt.empty());
                    });
        }

        @Override
        public CompletionStage<?> subscribe(MqttConfig.Subscription route) {
            return client.subscribeWith().topicFilter(route.topicFilter()).qos(qos(route.qos())).send()
                    .thenApply(ack -> {
                        var code = ack.getReasonCodes().getFirst();
                        if (code.isError()) {
                            throw rejected("SUBSCRIBE", code.getCode());
                        }
                        return ack;
                    });
        }

        @Override
        public CompletionStage<?> unsubscribe(MqttConfig.Subscription route) {
            return client.unsubscribeWith().topicFilter(route.topicFilter()).send().thenApply(ack -> {
                var code = ack.getReasonCodes().getFirst();
                if (code.isError()) {
                    throw rejected("UNSUBSCRIBE", code.getCode());
                }
                return ack;
            });
        }

        @Override
        public CompletableFuture<Void> disconnect() {
            return client.disconnect();
        }
    }
}
