package com.approok.mqtt.broker;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.net.SocketTimeoutException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import com.approok.core.json.JsonObject;
import com.approok.mqtt.broker.MqttQos1ResumeTest.Peer;
import io.netty.util.concurrent.DefaultEventExecutor;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.GlobalEventExecutor;
import io.netty.util.concurrent.ScheduledFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MqttJournalTest {
    @TempDir Path directory;
    private MqttBrokerApplication broker;

    private MqttBrokerApplication application(String limits) {
        return application(limits, new JsonObject().put("type", "journal").put("directory", directory.toString()));
    }

    private MqttBrokerApplication application(String limits, JsonObject store) {
        var json = new JsonObject("{\"listeners\":[{\"port\":0}]}");
        json.put("store", store);
        return MqttBrokerTest.application(MqttBrokerConfig.of(json.put("limits", new JsonObject(limits))));
    }

    private int start(String limits) throws Exception {
        broker = application(limits);
        MqttBrokerTest.deploy(broker);
        return broker.listenerAddresses().getFirst().getPort();
    }

    @AfterEach void stop() throws Exception {
        if (broker != null) MqttBrokerTest.stop(broker);
    }

    private Connection lockWriter() throws Exception {
        var connection = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("broker.db").toUri().toASCIIString());
        try (var sql = connection.createStatement()) {
            sql.execute("BEGIN IMMEDIATE");
            return connection;
        } catch (Exception failure) {
            connection.close();
            throw failure;
        }
    }

    @Test void groupCommitReleasesResponsesInOrderAndFailedGroupReleasesNone() throws Exception {
        var writer = new DefaultEventExecutor();
        var failure = new AtomicReference<SQLException>();
        try (var journal = MqttJournal.open(directory, writer, failure::set);
             var reader = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("broker.db").toUri().toASCIIString())) {
            writer.submit(() -> {
                var replies = new ArrayList<Integer>();
                journal.createSession("first");
                journal.afterCommit(() -> replies.add(1));
                journal.createSession("second");
                journal.afterCommit(() -> replies.add(2));
                assertEquals(0, storedSessionCount(reader));
                assertTrue(replies.isEmpty());
                journal.flush();
                assertEquals(2, storedSessionCount(reader));
                assertEquals(List.of(1, 2), replies);

                journal.createSession("rolled-back");
                journal.afterCommit(() -> replies.add(3));
                assertThrows(IllegalStateException.class, () -> journal.createSession("first"));
                assertNotNull(failure.get());
                journal.flush();
                assertEquals(2, storedSessionCount(reader));
                assertEquals(List.of(1, 2), replies);
                return null;
            }).get(5, SECONDS);
        } finally {
            writer.shutdownGracefully(0, 5, SECONDS).get(5, SECONDS);
        }
    }

    private static int storedSessionCount(Connection reader) throws SQLException {
        try (var statement = reader.createStatement(); var rows = statement.executeQuery("SELECT count(*) FROM sessions")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    @Test void unrelatedPingAndQos0DeliveryDoNotFlushAnOpenJournalBatch() throws Exception {
        int port = start("{}");
        try (var observer = new Peer(port); var publisher = new Peer(port);
             var reader = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("broker.db").toUri().toASCIIString())) {
            observer.connect("observer", true, false);
            observer.subscribe(0);
            publisher.connect("publisher", true, false);
            var server = privateField(broker, "server", MqttBrokerServer.class);
            var writer = privateField(server, "state", EventExecutor.class);
            writer.submit(() -> {
                server.journal().createSession("unrelated");
                assertTrue(privateField(server.journal(), "scheduledCommit", ScheduledFuture.class).cancel(false));
                return null;
            }).get(5, SECONDS);

            observer.pingBarrier();
            assertEquals(0, storedSessionCount(reader));
            var payload = new byte[]{23};
            publisher.publishAtMostOnce(payload);
            observer.expectAtMostOnce(payload);
            assertEquals(0, storedSessionCount(reader));

            writer.submit(server::flushJournal).get(5, SECONDS);
            assertEquals(1, storedSessionCount(reader));
        }
    }

    @Test void diskFullPreservesTheSqlErrorAndSuppressesDeferredResponses() throws Exception {
        var writer = new DefaultEventExecutor();
        var failure = new AtomicReference<SQLException>();
        try (var journal = MqttJournal.open(directory, writer, failure::set);
             var reader = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("broker.db").toUri().toASCIIString())) {
            writer.submit(() -> {
                journal.createSession("stable");
                journal.enqueue("stable", 1, "topic", new byte[8], 16);
                journal.acknowledge("stable", 1);
                journal.flush();
                var database = privateField(journal, "database", Connection.class);
                try (var sql = database.createStatement()) {
                    int pages;
                    try (var rows = sql.executeQuery("PRAGMA page_count")) {
                        assertTrue(rows.next());
                        pages = rows.getInt(1);
                    }
                    sql.execute("PRAGMA max_page_count=" + pages);
                }

                var responded = new AtomicBoolean();
                journal.createSession("must-roll-back");
                journal.afterCommit(() -> responded.set(true));
                var rejected = assertThrows(IllegalStateException.class,
                        () -> journal.enqueue("stable", 2, "topic", new byte[65536], 65544));
                var sqlError = assertInstanceOf(SQLException.class, rejected.getCause());
                assertEquals(13, sqlError.getErrorCode(), "SQLITE_FULL");
                assertSame(sqlError, failure.get());
                assertFalse(((java.util.Map<?, ?>) privateField(journal, "statements", java.util.Map.class))
                        .keySet().stream().anyMatch(sql -> sql.toString().startsWith("INSERT INTO deliveries")));
                journal.flush();
                assertFalse(responded.get());
                assertEquals(1, storedSessionCount(reader));
                return null;
            }).get(5, SECONDS);
        } finally {
            writer.shutdownGracefully(0, 5, SECONDS).get(5, SECONDS);
        }
    }

    @Test void cleanTakeoverDropsDeferredDeliveryPayloadBeforeReusingInflightBytes() throws Exception {
        int limit = 32;
        int port = start("{\"maxInflightBytesTotal\":" + limit + "}");
        try (var subscriber = new Peer(port); var publisher = new Peer(port)) {
            subscriber.connect("controller", false, false);
            subscriber.subscribe();
            subscriber.disconnectAndAwaitClose();
            publisher.connect("sensor", true, false);
            // Two fixed-header bytes, two UTF length bytes and a two-byte Packet Identifier.
            publisher.publishAndExpectAck(201, new byte[limit - 6 - publisher.topic.length()]);
        }

        var server = privateField(broker, "server", MqttBrokerServer.class);
        var writer = privateField(server, "state", EventExecutor.class);
        writer.submit(() -> {
            var session = server.storedSession("controller");
            var delivery = session.pending().iterator().next();
            var committed = new AtomicBoolean();
            session.markSending(delivery);
            server.afterJournalCommit(() -> {
                assertFalse(delivery.hasPayload());
                committed.set(true);
            });
            assertTrue(delivery.hasPayload());
            assertFalse(server.reserveInflight(1));

            var takeover = new MqttConnection(server, MqttBrokerConfig.defaults().limits());
            assertFalse(server.attach("controller", true, takeover).present());
            assertFalse(committed.get());
            assertFalse(delivery.hasPayload());
            assertTrue(server.reserveInflight(limit));
            server.releaseInflight(limit);
            server.flushJournal();
            assertTrue(committed.get());
            return null;
        }).get(5, SECONDS);
    }

    @Test void shutdownReportsFinalCommitFailureAndReleasesJournalOwnership() throws Exception {
        int port = start("{}");
        try (var peer = new Peer(port);
             var reader = DriverManager.getConnection("jdbc:sqlite:" + directory.resolve("broker.db").toUri().toASCIIString());
             var sql = reader.createStatement()) {
            peer.connect("observer", true, false);
            sql.execute("""
                    CREATE TABLE commit_check (session INTEGER REFERENCES sessions(key) DEFERRABLE INITIALLY DEFERRED)
                    """);
            sql.execute("""
                    CREATE TRIGGER fail_commit AFTER INSERT ON sessions
                    BEGIN INSERT INTO commit_check VALUES (-1); END
                    """);
            var server = privateField(broker, "server", MqttBrokerServer.class);
            var writer = privateField(server, "state", EventExecutor.class);
            var stopped = new CompletableFuture<Throwable>();
            var responded = new AtomicBoolean();
            writer.submit(() -> {
                var journal = server.journal();
                journal.createSession("must-roll-back"); // Only COMMIT checks the deferred foreign key.
                server.afterJournalCommit(() -> responded.set(true));
                // Exercise shutdown's own flush regardless of scheduler timing.
                assertTrue(privateField(journal, "scheduledCommit", ScheduledFuture.class).cancel(false));
                broker.stopApplication(result -> stopped.complete(result.cause()));
                return null;
            }).get(5, SECONDS);
            var failure = stopped.get(5, SECONDS);
            broker = null;

            assertInstanceOf(IllegalStateException.class, failure);
            assertEquals("MQTT journal commit failed", failure.getMessage());
            assertInstanceOf(SQLException.class, failure.getCause());
            assertTrue(failure.getCause().getMessage().contains("FOREIGN KEY"));
            assertFalse(responded.get());
            assertEquals(-1, peer.in.read());
            assertEquals(0, storedSessionCount(reader));
        }
        try (var reopened = MqttJournal.open(directory, GlobalEventExecutor.INSTANCE, ignored -> {})) { }
    }

    private static <T> T privateField(Object object, String name, Class<T> type) throws ReflectiveOperationException {
        var field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(object));
    }

    private static void expectNoFrame(Peer peer) throws Exception {
        peer.socket.setSoTimeout(150);
        try {
            assertThrows(SocketTimeoutException.class, peer.in::read, "reply escaped while the database writer was locked");
        } finally {
            peer.socket.setSoTimeout(5000);
        }
    }

    @ParameterizedTest @CsvSource({"2,4096", "64,50"})
    void lockedWriterDelaysPubackAndPingrespWhileIngressStillEnforcesBounds(int jobs, int bytes) throws Exception {
        int port = start("{\"maxPendingFanoutJobs\":" + jobs + ",\"maxPendingFanoutBytes\":" + bytes + "}");
        try (var witness = new Peer(port); var reliable = new Peer(port);
             var publisher = new Peer(port); var burst = new Peer(port)) {
            witness.connect("q0", true, false);
            witness.subscribe(0); // First fan-out target witnesses entry into the routing job.
            reliable.connect("q1", false, false);
            reliable.subscribe();
            publisher.connect("pub", true, false);
            burst.connect("burst", true, false);
            byte[] payload = {42};
            try (var lock = lockWriter()) {
                publisher.publish(101, payload);
                witness.expectAtMostOnce(payload);
                expectNoFrame(publisher);
                byte[] pings = new byte[128];
                for (int i = 0; i < pings.length; i += 2) pings[i] = (byte) 0xc0;
                burst.out.write(pings);
                burst.out.flush();
                assertEquals(-1, burst.in.read(), "the I/O loop must shed excess packets while the writer is blocked");
                assertEquals(42, broker.getContextEventLoopGroup().next().submit(() -> 42).get(1, SECONDS));
            }
            publisher.expectHeader(0x40, 2);
            assertEquals(101, publisher.in.readUnsignedShort());
            int id = reliable.expectPublish(false, payload);
            try (var lock = lockWriter()) {
                reliable.puback(id);
                reliable.send(0xc0, new byte[0]);
                expectNoFrame(reliable);
            }
            reliable.expectHeader(0xd0, 0);
        }
    }

    @Test void failedStoreWriteClosesBrokerWithoutAckAndPreviouslyAcceptedMessageRecovers() throws Exception {
        int port = start("{}");
        byte[] accepted = {11};
        try (var subscriber = new Peer(port); var publisher = new Peer(port)) {
            subscriber.connect("controller", false, false);
            subscriber.subscribe();
            subscriber.disconnectAndAwaitClose();
            publisher.connect("publisher", true, false);
            publisher.publishAndExpectAck(201, accepted);
            try (var lock = lockWriter()) { // Keep the write lock beyond the configured database busy timeout.
                publisher.publish(202, new byte[]{22});
                assertEquals(-1, publisher.in.read(), "failed commit must close without PUBACK");
                assertFalse(broker.isAcceptingMqttTraffic());
            }
        }
        stop();
        int recovered = start("{}");
        try (var subscriber = new Peer(recovered)) {
            subscriber.connect("controller", false, true);
            subscriber.puback(subscriber.expectPublish(false, accepted));
            subscriber.pingBarrier();
        }
    }

    @Test void stopTimesOutWithBlockedWriteAndKeepsOwnershipUntilCleanupFinishes() throws Exception {
        broker = application("{\"maxPendingFanoutJobs\":1}", new JsonObject().put("type", "journal")
                .put("directory", directory.toString()).put("stopTimeoutMillis", 200));
        MqttBrokerTest.deploy(broker);
        int port = broker.listenerAddresses().getFirst().getPort();
        byte[] active = {51};
        try (var witness = new Peer(port); var durable = new Peer(port); var pub = new Peer(port)) {
            witness.connect("witness", true, false);
            witness.subscribe(0);
            durable.connect("sub", false, false);
            durable.subscribe();
            durable.disconnectAndAwaitClose();
            pub.connect("pub", true, false);
            try (var lock = lockWriter()) {
                pub.publish(401, active);
                witness.expectAtMostOnce(active);
                expectNoFrame(pub);
                pub.publish(402, new byte[]{52});
                pub.send(0xc0, new byte[0]); // The second publish occupies the single worker-queue slot.
                assertEquals(-1, pub.in.read(), "the next packet must hit the admission limit before stop");
                var observed = new CompletableFuture<Throwable>();
                broker.stopApplication(result -> observed.complete(result.cause()));
                assertInstanceOf(TimeoutException.class, observed.get(2, SECONDS));
                assertFalse(broker.isAcceptingMqttTraffic());
                var busy = assertThrows(IOException.class, () -> {
                    try (var competing = MqttJournal.open(directory, GlobalEventExecutor.INSTANCE, ignored -> {})) { }
                });
                assertTrue(busy.getMessage().contains("already in use"));
            }
        }
        // A later observer sees the actual cleanup finish after the writer lock is released.
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        while (true) {
            try {
                stop();
                break;
            } catch (ExecutionException stillClosing) {
                if (!(stillClosing.getCause() instanceof TimeoutException) || System.nanoTime() >= deadline) throw stillClosing;
            }
        }
        int recovered = start("{}");
        try (var sub = new Peer(recovered)) {
            sub.connect("sub", false, true);
            sub.puback(sub.expectPublish(false, active));
            sub.pingBarrier(); // The queued second publication never entered the journal.
        }
    }

    @Test void journalHasOneOwnerAndAnInvalidDatabaseCannotBecomeReady() throws Exception {
        int port = start("{}");
        var competitor = application("{}");
        try {
            assertThrows(ExecutionException.class, () -> MqttBrokerTest.deploy(competitor));
            assertFalse(competitor.isAcceptingMqttTraffic());
            try (var peer = new Peer(port)) {
                peer.connect("live", true, false);
                peer.pingBarrier();
            }
        } finally {
            MqttBrokerTest.stop(competitor);
        }
        stop();
        Files.write(directory.resolve("broker.db"), new byte[]{1, 2, 3, 4, 5});
        assertThrows(ExecutionException.class, () -> start("{}"));
        assertFalse(broker.isAcceptingMqttTraffic());
    }

    @Test void cleanStartRemovesOfflineStateAndUnsubscribeSurvivesRestart() throws Exception {
        int port = start("{}");
        try (var sub = new Peer(port); var pub = new Peer(port); var other = new Peer(port)) {
            sub.connect("removed", false, false);
            sub.subscribe();
            sub.disconnectAndAwaitClose();
            pub.connect("pub", true, false);
            pub.publishAndExpectAck(301, new byte[]{1});
            try (var clean = new Peer(port)) { clean.connect("removed", true, false); }
            other.connect("unsubscribed", false, false);
            other.subscribe();
            other.unsubscribe();
        }
        stop();
        int recovered = start("{}");
        try (var sub = new Peer(recovered); var other = new Peer(recovered); var pub = new Peer(recovered)) {
            sub.connect("removed", false, false);
            other.connect("unsubscribed", false, true);
            pub.connect("pub", true, false);
            pub.publishAndExpectAck(302, new byte[]{2});
            sub.pingBarrier();
            other.pingBarrier();
        }
    }
}
