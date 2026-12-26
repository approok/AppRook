package com.approok.cache;

import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.type.TcpMessageCode;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import static com.approok.cache.PartitionPlacements.then;

/** The data protocol uses typed scalar keys and JSON values, with no Java objects decoded from the wire. */
final class PartitionData {
    private static final int MAX_KEY_CHARS = 16_384;
    private static final int MAX_VALUE_BYTES = 512 * 1024;
    private static final int MAX_WIRE_BYTES = 1024 * 1024;
    private static final int MAX_ACTIVE_WRITES = 32;
    private final Caching caching;
    private final PartitionPlacements placements;
    private final Set<PartitionPrimaryJournal.Scope> active = ConcurrentHashMap.newKeySet();

    private enum Operation { GET, PUT, REPLICA_PUT, FLUSH }
    private enum ReplyPath { LOCAL, REMOTE }

    private record Key(String type, String text) {
        static Key from(Object key) {
            Objects.requireNonNull(key, "key");
            String type = key.getClass().getName();
            String value = key.toString();
            if (value.length() > MAX_KEY_CHARS) throw new IllegalArgumentException("Partition key is too large");
            if (key instanceof String || key instanceof Character) {
                // Preserve Java UTF-16 code units, including unpaired surrogates.
                ByteBuffer chars = ByteBuffer.allocate(value.length() * Character.BYTES);
                value.chars().forEach(c -> chars.putChar((char) c));
                value = Base64.getEncoder().encodeToString(chars.array());
            }
            Key encoded = new Key(type, value);
            if (!key.equals(encoded.value())) throw new IllegalArgumentException("Unsupported partition key");
            return encoded;
        }

        Object value() {
            if (text.length() > MAX_KEY_CHARS * 3) throw new IllegalArgumentException("Partition key is too large");
            return switch (type) {
                case "java.lang.String" -> characters();
                case "java.lang.Character" -> {
                    String decoded = characters();
                    if (decoded.length() != 1) throw new IllegalArgumentException("Invalid character key");
                    yield decoded.charAt(0);
                }
                case "java.lang.Boolean" -> {
                    if (!text.equals("true") && !text.equals("false")) throw new IllegalArgumentException("Invalid boolean key");
                    yield Boolean.valueOf(text);
                }
                case "java.lang.Byte" -> Byte.valueOf(text);
                case "java.lang.Short" -> Short.valueOf(text);
                case "java.lang.Integer" -> Integer.valueOf(text);
                case "java.lang.Long" -> Long.valueOf(text);
                case "java.lang.Float" -> Float.valueOf(text);
                case "java.lang.Double" -> Double.valueOf(text);
                case "java.math.BigInteger" -> new BigInteger(text);
                case "java.math.BigDecimal" -> new BigDecimal(text);
                case "java.util.UUID" -> UUID.fromString(text);
                default -> throw new IllegalArgumentException("Unsupported partition key type");
            };
        }

        private String characters() {
            byte[] bytes = Base64.getDecoder().decode(text);
            if (bytes.length % Character.BYTES != 0 || bytes.length > MAX_KEY_CHARS * Character.BYTES)
                throw new IllegalArgumentException("Invalid string key");
            return ByteBuffer.wrap(bytes).asCharBuffer().toString();
        }
    }

    private record Request(PartitionPrimaryJournal.Scope scope, long term, Operation op, Key key, byte[] value, long sequence) {}
    private record Reply(byte[] value, long sequence) {}
    private record Delivery(CacheRemoteQueueEntry entry, Request request) {}

    PartitionData(Caching caching, PartitionPlacements placements) {
        this.caching = caching;
        this.placements = placements;
    }

    <V> Future<PartitionedCache<V>> open(CacheConfig<V> config, Class<V> valueType) {
        try {
            Objects.requireNonNull(valueType, "valueType");
            if (config instanceof QueueCacheConfig<?>)
                throw new IllegalArgumentException("Partition data requires a map cache");
            CacheConfig<?> snapshot = Json.decodeValue(Json.encode(config), CacheConfig.class);
            return then(placements.resolve(snapshot), placement -> {
                if (!PartitionKeyStrategy.BUILT_IN_ID.equals(placement.keyStrategy()))
                    throw new IllegalArgumentException("Partition data requires the built-in key strategy");
                return Future.succeededFuture(new PartitionedCache<>(this, snapshot, valueType));
            });
        } catch (Exception error) { return Future.failedFuture(error); }
    }

    <V> Future<V> put(CacheConfig<?> config, Object key, V value, Class<V> type) {
        return then(placements.onWorker(() -> {
            Key encoded = Key.from(key);
            byte[] json = Json.encodeToBytes(type.cast(Objects.requireNonNull(value, "value")), MAX_VALUE_BYTES);
            return new Request(null, 0, Operation.PUT, encoded, json, 0);
        }), draft -> then(route(config, draft, -1), reply -> {
            if (reply.sequence() < 1) throw new IllegalStateException("Invalid partition write acknowledgement");
            return Future.succeededFuture(value);
        }));
    }

    <V> Future<V> get(CacheConfig<?> config, Object key, Class<V> type) {
        return then(placements.onWorker(() -> Key.from(key)), encoded ->
                then(route(config, new Request(null, 0, Operation.GET, encoded, null, 0), -1),
                    reply -> placements.onWorker(() -> reply.value() == null ? null : decodeValue(reply.value(), type))));
    }

    Future<Void> flush(CacheConfig<?> config, int partition) {
        return then(route(config, new Request(null, 0, Operation.FLUSH, null, null, 0), partition),
                ignored -> Future.succeededFuture());
    }

    private Future<Reply> route(CacheConfig<?> config, Request draft, int explicitPartition) {
        return then(placements.resolve(config), placement -> {
            int partition = draft.key() == null ? explicitPartition
                    : PartitionLayout.partitionOf(draft.key().value(), PartitionKeyStrategy.builtIn(), placement.partitions().size());
            var scope = new PartitionPrimaryJournal.Scope(placement.cacheName(), placement.authorityIdentity(), partition);
            var request = new Request(scope, placement.primaryTerms().get(partition), draft.op(), draft.key(), draft.value(), 0);
            return send(placement.partitions().get(partition).getFirst(), request);
        });
    }

    private Future<Reply> send(String target, Request request) {
        String local = caching.getContext().getCacheReplicationIdentity();
        if (target.equals(local)) return dispatch(request, local);
        return placements.request(target, TcpMessageCode.TCP_COM_PARTITION_DATA, TcpMessageCode.TCP_COM_PARTITION_DATA_REPLY,
                request, MAX_WIRE_BYTES, MAX_WIRE_BYTES, Reply.class);
    }

    Future<Buffer> receive(AbstractInteractMessage message) {
        if (message.payloadLength() == 0 || message.payloadLength() > MAX_WIRE_BYTES)
            return Future.failedFuture("Invalid partition data request size");
        Future<Reply> received = then(placements.onWorker(() -> {
            var transport = caching.getCluster().getCommunicationSpi();
            if (!transport.isCurrentClusterSender(message))
                throw new IllegalStateException("Obsolete partition data connection");
            String sender = caching.getCluster().getNodeById(message.getNodeId()).getCacheReplicationIdentity();
            Buffer payload = message.getPayload();
            try { return execute(Json.decodeValue(payload, Request.class), sender, ReplyPath.REMOTE); }
            finally { payload.release(); }
        }), Function.identity());
        return then(received, reply -> placements.onWorker(() -> Json.encodeToBuffer(reply)));
    }

    private Future<Reply> dispatch(Request request, String sender) {
        return then(placements.onWorker(() -> execute(request, sender, ReplyPath.LOCAL)), Function.identity());
    }

    private Future<Reply> execute(Request request, String sender, ReplyPath path) {
        if (request.term() < 1 || request.scope() == null) throw new IllegalArgumentException("Invalid partition data request");
        PartitionPrimaryJournal shard = placements.recoverLocal(request.scope());
        if (request.op() == Operation.FLUSH) {
            shard.requirePrimary(request.term(), true);
            return writeOrFlush(request, shard, null, path);
        }
        Object key = request.key().value();
        shard.validateKey(key);
        return switch (request.op()) {
            case GET -> Future.succeededFuture(new Reply((byte[]) shard.readPrimary(request.term(), key), 0));
            case PUT -> {
                shard.requirePrimary(request.term(), false);
                if (decodeValue(request.value(), Object.class) == null) throw new IllegalArgumentException("Null partition value");
                yield writeOrFlush(request, shard, key, path);
            }
            case REPLICA_PUT -> {
                if (sender == null) throw new IllegalStateException("Partition replica sender is missing a durable identity");
                requireValue(request.value());
                shard.applyReplica(sender, request.term(), request.sequence(), mutation(key, request.value()));
                yield Future.succeededFuture(new Reply(null, request.sequence()));
            }
            case FLUSH -> throw new IllegalStateException("Unexpected partition operation");
        };
    }

    private Future<Reply> writeOrFlush(Request request, PartitionPrimaryJournal shard, Object key, ReplyPath path) {
        if (active.size() >= MAX_ACTIVE_WRITES || !active.add(request.scope()))
            throw new IllegalStateException("This partition has a write or replay in progress");
        Promise<Reply> result = Promise.promise();
        result.onComplete(ignored -> active.remove(request.scope()));
        then(drain(shard, request.term()), ignored -> {
            if (request.op() == Operation.FLUSH) return Future.succeededFuture(new Reply(null, 0));
            return then(placements.onWorker(() -> commit(request, shard, key)), sequence ->
                    replicateCommitted(shard, request.term(), sequence, path));
        }).onComplete(done -> {
            if (done.failed()) result.tryFail(done.cause());
            else result.tryComplete(done.result());
        });
        return result.future();
    }

    private static long commit(Request request, PartitionPrimaryJournal shard, Object key) {
        List<String> replicas = shard.replicasForWrite(request.term());
        List<CacheRemoteQueueEntry> deliveries = List.of();
        if (!replicas.isEmpty()) {
            var message = new CacheMessage<>();
            Buffer payload = Json.encodeToBuffer(request);
            try { message.setPayload(payload); } finally { payload.release(); }
            var entry = new CacheRemoteQueueEntry(replicas.getFirst(), message);
            deliveries = replicas.stream().map(entry::forPartitionReplica).toList();
        }
        return shard.commitPrimary(request.term(), mutation(key, request.value()), deliveries);
    }

    private Future<Reply> replicateCommitted(PartitionPrimaryJournal shard, long term, long sequence, ReplyPath path) {
        Promise<Reply> result = Promise.promise();
        drain(shard, term).onComplete(done -> {
            // Keep transport causes local. A remote caller only needs the durable write outcome.
            if (done.failed()) result.tryFail(new IllegalStateException(
                    "Partition write is durable on the primary; replica delivery is still pending",
                    path == ReplyPath.LOCAL ? done.cause() : null));
            else result.tryComplete(new Reply(null, sequence));
        });
        return result.future();
    }

    private Future<Void> drain(PartitionPrimaryJournal shard, long term) {
        Promise<Void> result = Promise.promise();
        deliverNext(shard, term, result);
        return result.future();
    }

    private void deliverNext(PartitionPrimaryJournal shard, long term, Promise<Void> result) {
        placements.onWorker(() -> {
            var entry = shard.nextPendingDelivery();
            if (entry == null) return null;
            shard.requirePrimary(term, true);
            Buffer body = entry.getMessage().getPayload();
            try {
                Request stored = Json.decodeValue(body, Request.class);
                return new Delivery(entry, new Request(stored.scope(), entry.operationTerm, Operation.REPLICA_PUT,
                        stored.key(), stored.value(), entry.sequence));
            } finally { body.release(); }
        }).onComplete(next -> {
            if (next.failed()) { result.tryFail(next.cause()); return; }
            Delivery delivery = next.result();
            if (delivery == null) { result.tryComplete(); return; }
            then(send(delivery.entry().targetIdentity, delivery.request()), ack -> placements.onWorker(() -> {
                if (ack.sequence() != delivery.entry().sequence) throw new IllegalStateException("Invalid partition replica acknowledgement");
                shard.acknowledge(delivery.entry().index);
                return (Void) null;
            })).onComplete(acked -> {
                if (acked.failed()) result.tryFail(acked.cause());
                else deliverNext(shard, term, result);
            });
        });
    }

    private static CacheDurableStore.Mutation mutation(Object key, byte[] value) {
        return new CacheDurableStore.Mutation(key, value, null, false, null, null);
    }

    private static void requireValue(byte[] value) {
        if (value == null || value.length == 0 || value.length > MAX_VALUE_BYTES)
            throw new IllegalArgumentException("Invalid partition value size");
    }

    private static <V> V decodeValue(byte[] value, Class<V> type) {
        requireValue(value);
        Buffer body = Buffer.buffer(value);
        try { return Json.decodeValue(body, type); } finally { body.release(); }
    }
}
