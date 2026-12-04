package com.approok.cache;

import com.approok.core.async.AsyncResult;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.type.TopologyChangeEventType;
import org.apache.commons.lang3.SerializationUtils;
import java.io.Serializable;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;
import static org.junit.jupiter.api.Assertions.*;

/** Deterministic links: actual RPC handlers and wire serialization, independently lossy replies. */
final class FailoverHarness implements AutoCloseable {
    record Delivery(ReplicationFixture source, ReplicationFixture target, ReplicationFixture.Sent sent) {}
    final Map<String, ReplicationFixture> nodes = new LinkedHashMap<>();
    final Deque<Runnable> network = new ArrayDeque<>();
    final List<Delivery> deliveries = new ArrayList<>();
    final Set<String> offline = new HashSet<>();
    Predicate<Delivery> drop = delivery -> false;
    java.util.function.Consumer<Delivery> before = delivery -> {};
    final Path root;
    FailoverHarness(Path root) { this.root = root; }
    ReplicationFixture add(String id) { return add(id, id); }
    ReplicationFixture add(String id, String directory) {
        ReplicationFixture fixture = new ReplicationFixture(id, 64, root.resolve(directory)); nodes.put(id, fixture);
        fixture.transport = sent -> network.addLast(() -> deliver(fixture, sent));
        refresh(); return fixture;
    }
    void refresh() {
        for (ReplicationFixture source : nodes.values()) for (ReplicationFixture target : nodes.values()) {
            if (source == target) continue;
            var member = source.cluster.getNodes().get(target.context.id());
            if (member == null) member = source.node(target.context.id(), !offline.contains(target.context.id()));
            member.setCacheReplicationIdentity(target.context.getCacheReplicationIdentity());
            if (offline.contains(target.context.id())) member.setComSocket(null);
            else if (member.getComSocket() == null) member.setComSocket(source.socket());
            source.caching.getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_RECONNECTED, member);
        }
        for (ReplicationFixture source : nodes.values()) {
            if (source.cache.primaryHandoff.state.identity == null && source.cluster.getNodes().containsKey("primary"))
                source.cache.setPrimaryNodeId("primary");
        }
    }
    void offline(String id) {
        offline.add(id);
        for (var source : nodes.values()) if (!source.context.id().equals(id)) {
            var member = source.cluster.getNodes().get(id); if (member != null) member.setComSocket(null);
        }
    }
    void online(String id) { offline.remove(id); refresh(); }
    void promote(String id, String... exclude) {
        var selected = nodes.get(id); selected.cache.setPrimaryNodeId(id);
        var announcement = selected.cache.primaryHandoff.announcement();
        Set<String> excluded = Set.of(exclude);
        for (var fixture : nodes.values()) if (fixture != selected && !excluded.contains(fixture.context.id()))
            fixture.cache.primaryHandoff.accept(announcement);
    }
    void drain() {
        for (int step = 0; step < 10_000; step++) {
            nodes.values().forEach(ReplicationFixture::run);
            if (network.isEmpty() && nodes.values().stream().allMatch(fixture -> fixture.tasks.isEmpty())) return;
            if (!network.isEmpty()) network.removeFirst().run();
        }
        throw new AssertionError("Failover did not quiesce");
    }
    private void deliver(ReplicationFixture source, ReplicationFixture.Sent sent) {
        ReplicationFixture target = nodes.get(sent.node().id());
        if (target == null || offline.contains(target.context.id()) || offline.contains(source.context.id())) return;
        Delivery delivery = new Delivery(source, target, sent); deliveries.add(delivery);
        before.accept(delivery);
        var message = sent.message(); List<AsyncResult<?>> replies = new ArrayList<>();
        switch (message.getCode()) {
            case TcpMessageCode.TCP_COM_CACHE_HANDOFF -> target.caching.getCacheMessageHandler().handoff(message, replies::add);
            case TcpMessageCode.TCP_COM_CACHE_SET_PNID -> target.caching.getCacheMessageHandler().setPrimaryNodeId(message, replies::add);
            case TcpMessageCode.TCP_COM_CACHE_PUT -> target.caching.getCacheMessageHandler().put(message, replies::add);
            case TcpMessageCode.TCP_COM_CACHE_REMOVE -> target.caching.getCacheMessageHandler().remove(message, replies::add);
            default -> throw new AssertionError("Unexpected message " + message.getCode());
        }
        assertEquals(1, replies.size()); AsyncResult<?> result = replies.getFirst();
        if (drop.test(delivery)) return;
        if (result.failed()) { sent.reply().handle(new TCPMessage(result.cause())); return; }
        CacheMessage<Object> ack = new CacheMessage<>(); ack.setReplicationStream(message.getReplicationStream());
        ack.setReplicationSequence(message.getReplicationSequence()); ack.setDurableReceipt(message.isDurableReceipt());
        ack.setPrimaryTerm(message.getPrimaryTerm()); ack.setPrimaryIdentity(message.getPrimaryIdentity());
        if (message.getCode() == TcpMessageCode.TCP_COM_CACHE_HANDOFF) ack.setValue(result.result());
        else if (message.getCode() == TcpMessageCode.TCP_COM_CACHE_REMOVE) {
            Buffer keys = Buffer.buffer(SerializationUtils.serialize((Serializable) result.result()));
            try { ack.setPayload(keys); } finally { keys.release(); }
        }
        Buffer body = ack.serialize();
        try { sent.reply().handle(new TCPMessage(body).setStatus(AsyncMessageStatus.SUCCEEDED)); }
        finally { body.release(); }
    }
    void remove(String id) {
        ReplicationFixture removed = nodes.remove(id); if (removed != null) removed.close();
        for (var fixture : nodes.values()) fixture.cluster.getNodes().remove(id);
    }
    @Override public void close() { nodes.values().forEach(ReplicationFixture::close); }
}
