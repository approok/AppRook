package com.approok.core.socket.tcp;

import com.approok.cache.CacheMessage;
import com.approok.cache.CacheSyncHolder;
import com.approok.cache.query.eval.EvalResult;
import com.approok.core.buffer.Buffer;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.telemetry.WiTelemetryMessage;
import com.approok.core.telemetry.WiTelemetryType;
import com.approok.core.type.QueueEntryStatus;
import com.approok.core.worker.AbstractQueueEntry;
import com.approok.core.worker.QueueEntryImpl;
import org.apache.commons.lang3.SerializationException;
import org.apache.commons.lang3.SerializationUtils;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLPeerUnverifiedException;
import java.io.InvalidClassException;
import java.io.Serializable;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ClusterMessageTypeTest {
    private record Sample(String text) implements Serializable {
        static final AtomicInteger created = new AtomicInteger();

        Sample { created.incrementAndGet(); }
    }

    private record Container(Sample sample) implements Serializable {}

    private static ClusterMessageDecoder policy(boolean requireTls, Set<String> types) {
        return new NetworkClientConfig().withClusterMessagePolicy(requireTls, types).clusterMessages();
    }

    private static byte[] envelope(Serializable value) {
        var message = new CacheMessage<Serializable>();
        message.setValue(value);
        return SerializationUtils.serialize(message);
    }

    @Test
    void bothTransportsRequireEveryApplicationClassBeforeConstruction() throws Exception {
        var value = new Container(new Sample("example"));
        byte[] bytes = envelope(value);
        for (boolean tls : List.of(true, false)) {
            Sample.created.set(0);
            var partial = policy(tls, Set.of(Container.class.getName()));
            assertThrows(InvalidClassException.class, () -> partial.read(bytes));
            assertEquals(0, Sample.created.get());
            var names = new HashSet<>(Set.of(Container.class.getName(), Sample.class.getName()));
            var complete = policy(tls, names);
            names.clear();
            assertEquals(value, ((CacheMessage<?>) complete.read(bytes)).getValue());
            assertEquals(1, Sample.created.get());
            assertThrows(InvalidClassException.class, () -> complete.read(SerializationUtils.serialize(value.sample())));
            assertEquals(1, Sample.created.get());
            assertInstanceOf(TCPMessage.class, partial.read(SerializationUtils.serialize(new TCPMessage())));
        }
    }

    @Test
    void telemetryAndQueueValuesNeedSeparateExactRegistrations() throws Exception {
        var sample = envelope(new WiTelemetryMessage().setType(WiTelemetryType.CLUSTER));
        var job = envelope(AbstractQueueEntry.create("local test"));
        for (boolean tls : List.of(true, false)) {
            var telemetry = policy(tls, Set.of(WiTelemetryMessage.class.getName(), WiTelemetryType.class.getName()));
            var queue = policy(tls, Set.of(QueueEntryImpl.class.getName(), AbstractQueueEntry.class.getName(),
                    QueueEntryStatus.class.getName()));
            assertThrows(InvalidClassException.class, () -> telemetry.read(job));
            assertThrows(InvalidClassException.class, () -> queue.read(sample));
            var decoded = assertInstanceOf(WiTelemetryMessage.class, ((CacheMessage<?>) telemetry.read(sample)).getValue());
            assertEquals(WiTelemetryType.CLUSTER, decoded.getType());
            var entry = assertInstanceOf(QueueEntryImpl.class, ((CacheMessage<?>) queue.read(job)).getValue());
            assertEquals("local test", entry.getVal());
            assertThrows(InvalidClassException.class,
                    () -> queue.read(envelope(AbstractQueueEntry.create(new Sample("unregistered")))));
        }
    }

    @Test
    void applicationArrayElementsAndImmutableCollectionsUseTheSamePolicy() throws Exception {
        var sample = new Sample("array");
        byte[] bytes = envelope(new Sample[] {sample});
        for (boolean tls : List.of(true, false)) {
            Sample.created.set(0);
            assertThrows(InvalidClassException.class, () -> policy(tls, Set.of()).read(bytes));
            assertEquals(0, Sample.created.get());
            var registered = policy(tls, Set.of(Sample.class.getName()));
            var message = (CacheMessage<?>) registered.read(bytes);
            assertArrayEquals(new Sample[] {sample}, (Sample[]) message.getValue());
            var values = List.of("text", 42);
            assertEquals(values, ((CacheMessage<?>) policy(tls, Set.of()).read(envelope((Serializable) values))).getValue());
        }
    }

    @Test
    void lazyEventBusBodiesAndCopiesRetainReceivingPolicy() throws Exception {
        var sample = new Sample("body");
        var outgoing = new EventBusMessage(sample);
        byte[] bytes = SerializationUtils.serialize(outgoing);
        assertEquals(sample, outgoing.getBodyAsObject());
        for (boolean tls : List.of(true, false)) {
            Sample.created.set(0);
            var received = (EventBusMessage) policy(tls, Set.of()).read(bytes);
            assertThrows(SerializationException.class, received::getBodyAsObject);
            assertThrows(SerializationException.class, received.copy()::getBodyAsObject);
            assertEquals(0, Sample.created.get());
            var trusted = (EventBusMessage) policy(tls, Set.of(Sample.class.getName())).read(bytes);
            assertEquals(0, Sample.created.get());
            assertEquals(sample, trusted.copy().getBodyAsObject());
            assertEquals(1, Sample.created.get());
        }
    }

    @Test
    void separatelyEncodedCacheRepliesRetainTheReceivingPolicy() throws Exception {
        var sample = new Sample("reply");
        var inner = new CacheMessage<Serializable>();
        inner.setValue(sample);
        var sync = new CacheSyncHolder();
        sync.getEntries().add(inner);
        var encoded = SerializationUtils.serialize(new EventBusMessage(sync));
        for (boolean tls : List.of(true, false)) {
            var restricted = policy(tls, Set.of());
            Sample.created.set(0);
            var message = restricted.read(encoded);
            assertThrows(SerializationException.class, message::deserializePayload);
            assertEquals(0, Sample.created.get());
            var permitted = policy(tls, Set.of(Sample.class.getName())).read(encoded);
            CacheSyncHolder result = permitted.deserializePayload();
            assertEquals(sample, result.getEntries().getFirst().getValue());
            assertEquals(1, Sample.created.get());
            byte[] query = SerializationUtils.serialize(new EventBusMessage(new EvalResult<>()));
            assertInstanceOf(EvalResult.class, restricted.read(query).deserializePayload());
        }
    }

    @Test
    void registrationRequiresExactSerializableClassNames() {
        for (boolean tls : List.of(true, false)) {
            for (String name : List.of("", Sample.class.getPackageName(), Sample.class.getPackageName() + ".*",
                    Object.class.getName(), Sample[].class.getName())) {
                assertThrows(IllegalArgumentException.class, () -> policy(tls, Set.of(name)), name);
            }
        }
    }

    @Test
    void noPeerCannotConstructEvenARegisteredValue() throws Exception {
        var frame = Buffer.buffer(envelope(new Sample("socket")));
        try {
            for (boolean tls : List.of(true, false)) {
                var socket = new TCPMessageSocket();
                try {
                    var failure = new AtomicReference<Throwable>();
                    socket.acceptClusterMessages(policy(tls, Set.of(Sample.class.getName())));
                    socket.onExceptionCaught(failure::set);
                    Sample.created.set(0);
                    socket.processEof(Set.of(frame));
                    assertEquals(0, Sample.created.get());
                    assertInstanceOf(SSLPeerUnverifiedException.class, failure.get());
                } finally {
                    socket.doClose();
                }
            }
        } finally {
            frame.release();
        }
    }
}
