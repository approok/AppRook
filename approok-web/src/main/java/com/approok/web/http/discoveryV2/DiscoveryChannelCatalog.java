package com.approok.web.http.discoveryV2;

import static com.approok.core.type.TcpMessageCode.TCP_CHANNEL_DOCUMENTS;
import static com.approok.core.type.TcpMessageCode.TCP_CHANNEL_DOCUMENTS_REPLY;
import static com.approok.web.http.discoveryV2.ChannelSnapshot.JSON;

import com.approok.core.Context;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.AsyncMessageStatus;
import com.fasterxml.jackson.core.SerializableString;
import com.fasterxml.jackson.core.io.CharacterEscapes;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufOutputStream;
import java.nio.charset.StandardCharsets;

/** Latest complete snapshot per current member connection, with conditional refreshes. */
final class DiscoveryChannelCatalog {
    private static final String CAPABILITY = "channelCatalogVersion";
    private static final int MAX_FRAME_BYTES = 1024 * 1024;
    // JSON strings may contain the cluster transport's literal <EOM> delimiter.
    private static final ObjectWriter WIRE_JSON = JSON.writer(new CharacterEscapes() {
        public int[] getEscapeCodesForAscii() {
            int[] codes = standardAsciiEscapesForJSON();
            codes['<'] = ESCAPE_STANDARD;
            return codes;
        }
        public SerializableString getEscapeSequence(int character) { return null; }
    });
    private final Context context;
    private final ChannelSnapshot local;
    private final ThreadPoolExecutor worker;
    private final CatalogReplyWindow replies = new CatalogReplyWindow();
    private final Map<String, Peer> peers = new HashMap<>();
    private AutoCloseable registration;
    private ScheduledFuture<?> timer;

    /**
     * Tracks the channel catalog state received from one peer.
     */
    private static final class Peer {
        final ClusterNode node;
        final Object connection;
        String request;
        long lastAttempt;
        boolean available;
        ObjectNode snapshot;
        Peer(ClusterNode node) { this.node = node; connection = node.getComSocket(); }
    }

    DiscoveryChannelCatalog(Context context) {
        this.context = context;
        local = new ChannelSnapshot(context);
        worker = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8),
                Thread.ofPlatform().daemon().name("approok-channel-catalog-", 0).factory());
        worker.allowCoreThreadTimeOut(true);
    }

    /** Runs catalog work in a bounded queue shared by HTTP readers and cluster peers on this node. */
    <T> CompletableFuture<T> submit(Supplier<T> task) {
        try { return CompletableFuture.supplyAsync(task, worker); }
        catch (RejectedExecutionException busy) { return CompletableFuture.failedFuture(busy); }
    }

    synchronized void registerPublisher() {
        if (registration != null) return;
        registration = context.cluster().getCommunicationSpi().registerSystemHandler(TCP_CHANNEL_DOCUMENTS, this::publish);
        context.getAttributes().put(CAPABILITY, 1);
    }

    private void publish(AbstractInteractMessage request) {
        var socket = request.getSocket();
        var slot = replies.reserve(socket);
        if (slot == null) return; // The polling peer times out and retries on its next turn.
        var sender = context.cluster().getNodes().get(request.getNodeId());
        request.setCode(TCP_CHANNEL_DOCUMENTS_REPLY).setNodeId(context.id());
        if (sender == null || !Boolean.TRUE.equals(sender.getAttributes().get("isHttpDiscoveryServer"))) {
            slot.send(null, () -> request.replyAndTerminate(AsyncMessageStatus.FAILED, null, new IllegalStateException("Discovery role required")));
            return;
        }
        submit(() -> {
            var payload = request.getPayload();
            JsonObject known;
            try { known = payload.toJsonObject(); }
            finally { payload.release(); }
            var snapshot = local.current();
            if (snapshot.path("instance").asText().equals(known.getString("instance"))
                    && snapshot.path("revision").asLong() == known.getLong("revision", -1L)) {
                snapshot = JSON.createObjectNode().put("version", 1).put("nodeId", context.id())
                        .put("instance", snapshot.path("instance").asText()).put("revision", snapshot.path("revision").asLong());
            }
            return frame(request, snapshot);
        }).whenComplete((frame, failure) -> {
            if (failure == null) slot.send(frame, () -> socket.writeAndFlush(frame));
            else {
                var reason = failure.getCause() == null ? failure : failure.getCause();
                String message = reason instanceof SnapshotTooLarge ? "Channel snapshot exceeds 1 MiB" : "Channel snapshot unavailable";
                slot.send(null, () -> request.replyAndTerminate(AsyncMessageStatus.FAILED, null, new IllegalStateException(message)));
            }
        });
    }

    /**
     * Signals that a catalog snapshot exceeded the response size limit.
     */
    private static final class SnapshotTooLarge extends RuntimeException {}

    /** Builds the entire wire frame on the catalog worker. The socket takes ownership on write. */
    private ByteBuf frame(AbstractInteractMessage request, ObjectNode snapshot) {
        var allocator = request.getSocket().alloc();
        var json = allocator.heapBuffer(4096, MAX_FRAME_BYTES);
        try {
            try { WIRE_JSON.writeValue((java.io.OutputStream)new ByteBufOutputStream(json), snapshot); }
            catch (java.io.IOException | IndexOutOfBoundsException invalid) {
                if (invalid instanceof IndexOutOfBoundsException || invalid.getCause() instanceof IndexOutOfBoundsException)
                    throw new SnapshotTooLarge();
                throw new IllegalArgumentException("Channel snapshot encoding failed", invalid);
            }
            var reply = new TCPMessage(Buffer.buffer(json));
            reply.setId(request.getId());
            reply.setCode(TCP_CHANNEL_DOCUMENTS_REPLY).setNodeId(context.id()).setStatus(AsyncMessageStatus.SUCCEEDED);
            reply.repliedNode(context.name());
            reply.setTerminated(true);
            var serialized = reply.serialize();
            try {
                int size = serialized.length() + TCPMessage.TCP_MESSAGE_INDICATOR.length();
                if (size > MAX_FRAME_BYTES) throw new SnapshotTooLarge();
                var frame = allocator.directBuffer(size, size);
                try {
                    frame.writeBytes(serialized.byteBuf());
                    frame.writeCharSequence(TCPMessage.TCP_MESSAGE_INDICATOR, StandardCharsets.US_ASCII);
                    return frame;
                } catch (Throwable failure) { frame.release(); throw failure; }
            } finally { serialized.release(); }
        } finally { json.release(); }
    }

    synchronized void startServing() {
        if (timer == null) timer = context.getContextEventLoopGroup().next().scheduleWithFixedDelay(() -> {
            try { refresh(); }
            catch (RuntimeException failure) { context.logger().warn("Channel catalog refresh: " + failure.getMessage()); }
        }, 0, 2, TimeUnit.SECONDS);
    }

    synchronized void stopServing() {
        if (timer != null) timer.cancel(false);
        timer = null;
        for (var peer : peers.values()) cancel(peer);
        peers.clear();
    }

    synchronized void close() {
        stopServing();
        worker.shutdown();
        if (registration != null) {
            try { registration.close(); }
            catch (Exception failure) { context.logger().error(failure); }
            registration = null;
        }
    }

    private void cancel(Peer peer) {
        if (peer.request != null) context.cluster().getCommunicationSpi().cancelRequest(peer.request);
        peer.request = null;
    }

    private boolean current(Peer peer) {
        return context.cluster().getNodes().get(peer.node.id()) == peer.node
                && peer.node.getComSocket() == peer.connection;
    }

    private synchronized void refresh() {
        if (timer == null) return;
        peers.values().removeIf(peer -> {
            if (current(peer)) return false;
            cancel(peer);
            return true;
        });
        for (var node : context.cluster().getRemoteNodes()) {
            if (node.getComSocket() != null && Integer.valueOf(1).equals(node.getAttributes().get(CAPABILITY)))
                peers.computeIfAbsent(node.id(), ignored -> new Peer(node));
        }
        long now = System.nanoTime();
        for (var peer : peers.values()) {
            if (peer.request != null && now - peer.lastAttempt > TimeUnit.SECONDS.toNanos(4)) {
                cancel(peer);
                peer.available = false;
            }
        }
        long active = peers.values().stream().filter(p -> p.request != null).count();
        var ready = peers.values().stream().filter(p -> p.request == null)
                .sorted(Comparator.comparingLong(p -> p.lastAttempt)).limit(Math.max(0, 16 - active)).toList();
        for (var peer : ready) {
            var known = new JsonObject();
            if (peer.snapshot != null) known.put("instance", peer.snapshot.path("instance").asText())
                    .put("revision", peer.snapshot.path("revision").asLong());
            var request = new TCPMessage().setCode(TCP_CHANNEL_DOCUMENTS).setPayload(known.toBuffer());
            peer.request = request.getId();
            peer.lastAttempt = now;
            context.cluster().getCommunicationSpi().send(peer.node, request, 3000,
                    response -> receive(peer, request.getId(), response));
        }
    }

    private synchronized void receive(Peer peer, String id, AbstractInteractMessage response) {
        if (peers.get(peer.node.id()) != peer || !current(peer) || !id.equals(peer.request)) return;
        if (response.failed() || response.getSocket() != peer.connection || !peer.node.id().equals(response.getNodeId())) {
            peer.available = false;
            peer.request = null;
            return;
        }
        submit(() -> {
            var payload = response.getPayload();
            try { return (ObjectNode) JSON.readTree(payload.getBytes()); }
            catch (java.io.IOException malformed) { throw new IllegalArgumentException(malformed); }
            finally { payload.release(); }
        }).whenCompleteAsync((decoded, failure) -> accept(peer, id, decoded, failure), response.getSocket().eventLoop());
    }

    private synchronized void accept(Peer peer, String id, ObjectNode next, Throwable failure) {
        if (peers.get(peer.node.id()) != peer || !current(peer) || !id.equals(peer.request)) return;
        peer.request = null;
        peer.available = false;
        if (failure != null || next == null) return;
        try {
            if (next.path("version").asInt() != 1 || !peer.node.id().equals(next.path("nodeId").asText())
                    || !next.path("instance").isTextual() || !next.path("revision").isIntegralNumber()) return;
            var old = peer.snapshot;
            boolean same = old != null && old.get("instance").equals(next.get("instance"));
            if (same && old.path("revision").asLong() > next.path("revision").asLong()) return;
            if (next.path("entries").isArray()) peer.snapshot = next;
            else if (!same || !old.get("revision").equals(next.get("revision"))) return;
            peer.available = true;
        } catch (Exception malformed) { context.logger().warn("Invalid channel snapshot from " + peer.node.id()); }
    }

    ObjectNode read(boolean cluster, String protocol, String query, String id, String variant, int offset, int limit) {
        var snapshots = new ArrayList<ObjectNode>();
        snapshots.add(local.current());
        var result = JSON.createObjectNode().put("version", 1).put("cluster", context.cluster().getName());
        var missing = result.putArray("pendingNodes");
        if (cluster) synchronized (this) {
            for (var node : context.cluster().getRemoteNodes()) {
                Peer peer = peers.get(node.id());
                if (peer != null && current(peer) && peer.available) snapshots.add(peer.snapshot);
                else missing.add(node.id());
            }
        }
        Map<String, ObjectNode> matches = new TreeMap<>();
        String needle = query.strip().toLowerCase(Locale.ROOT);
        var protocols = List.of(protocol.split(","));
        for (var snapshot : snapshots) for (var entry : snapshot.path("entries")) {
            String key = entry.path("id").asText();
            String rev = entry.path("variant").asText();
            if (id != null && !id.equals(key) || variant != null && !variant.equals(rev)) continue;
            if (!protocol.isEmpty() && !protocols.contains(entry.path("protocol").asText())) continue;
            if (!needle.isEmpty() && List.of("summary","description","address","service","operation","tags").stream()
                    .map(entry::path).map(JsonNode::toString).noneMatch(v -> v.toLowerCase(Locale.ROOT).contains(needle))) continue;
            var row = matches.computeIfAbsent(key + "/" + rev, ignored -> {
                ObjectNode copy = ((ObjectNode)entry).deepCopy();
                copy.remove("binding");
                if (id == null) copy.remove(List.of("input", "responses", "exceptions"));
                copy.putArray("sources");
                return copy;
            });
            row.withArray("sources").addObject().put("nodeId", snapshot.path("nodeId").asText())
                    .put("nodeName", snapshot.path("nodeName").asText()).put("binding", entry.path("binding").asText());
        }
        if (id != null) {
            if (matches.isEmpty()) return null;
            return matches.values().iterator().next();
        }
        var page = result.put("total", matches.size()).putArray("entries");
        matches.values().stream().sorted(Comparator.comparing(e -> e.path("summary").asText()))
                .skip(offset).limit(limit).forEach(page::add);
        return result;
    }
}
