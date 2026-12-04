package com.approok.cache;

import com.approok.cache.query.expr.CacheQuery;
import java.nio.file.Path;

/** Deliberately bypasses shutdown hooks and close() to exercise process-crash recovery. */
public final class DurableCacheProcess {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[1]);
        if (args[0].equals("receive")) {
            ReplicationFixture receiver = new ReplicationFixture("replica-v2", 64, root.resolve("receiver"));
            CacheMessage<?> request = org.apache.commons.lang3.SerializationUtils.deserialize(java.nio.file.Files.readAllBytes(root.resolve("incoming.bin")));
            receiver.cache.setPrimaryNodeId(request.getPrimaryNodeId());
            receiver.cache.addEntryUpdateListeners((event, key, previous, value) -> Runtime.getRuntime().halt(27));
            receiver.caching.getCacheMessageHandler().put(request, ignored -> { throw new AssertionError("ACK sent before crash"); });
            throw new AssertionError("Receiver did not crash");
        }
        ReplicationFixture sender = new ReplicationFixture("primary", 64, root.resolve("sender"));
        ReplicationFixture receiver = new ReplicationFixture("replica", 64, root.resolve("receiver"));
        var target = sender.node("replica", args[0].equals("apply"));
        target.setCacheReplicationIdentity(receiver.context.getCacheReplicationIdentity());
        if (args[0].equals("enqueue")) {
            if (!sender.cache.put("k", "first").succeeded()) throw new AssertionError("PUT was not accepted");
            if (!sender.cache.remove(CacheQuery.all()).succeeded()) throw new AssertionError("REMOVE was not accepted");
            if (!sender.cache.put("k", "last").succeeded()) throw new AssertionError("Second PUT was not accepted");
            if (sender.cache.getRemoteQueue().size() != 3) throw new AssertionError("Missing outbox entries");
            Runtime.getRuntime().halt(23);
        }
        if (args[0].equals("apply")) {
            receiver.cache.addEntryUpdateListeners((event, key, previous, value) -> Runtime.getRuntime().halt(24));
            sender.ready(target);
            sender.apply(0, receiver);
            throw new AssertionError("Receiver did not crash before ACK");
        }
        if (args[0].equals("ack")) {
            sender.ready(target); sender.apply(0, receiver);
            // Emulate a crash after the ACK transaction was forced, before in-memory dequeue.
            long sequence = sender.sent.getFirst().message().getReplicationSequence();
            sender.cache.durableStore.acknowledge(sequence);
            Runtime.getRuntime().halt(25);
        }
        if (args[0].equals("commit")) {
            // The same receiver transaction used by applyReplication, just before the RAM mutation.
            receiver.cache.durableStore.mutate(new CacheDurableStore.Mutation("committed", "value", null,
                    false, "commit-stream", new CacheDurableStore.Receipt(1, com.approok.core.type.TcpMessageCode.TCP_COM_CACHE_PUT, null)));
            Runtime.getRuntime().halt(26);
        }
        throw new IllegalArgumentException(args[0]);
    }
}
