package com.approok.cache;

import com.approok.cache.snapshot.*;
import com.approok.cache.query.aggregate.AggregateLimits;
import com.approok.cache.query.eval.ScalarAggregateEvaluator;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.*;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.*;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.socket.tcp.TCPMessageSocket;
import io.netty.channel.ChannelFutureListener;
import java.util.*;
import java.util.function.Consumer;
import static com.approok.cache.snapshot.SnapshotException.Code.*;
import static com.approok.cache.snapshot.SnapshotProtocol.*;

/**
 * Manages ephemeral immutable cache views scoped to one target. Begin an attempt,
 * publish the complete dataset, then query using the acknowledged ready handle.
 * Invalidate the ticket on completion or failed loading. Remote views are tied to
 * the owner connection and the target's service lifetime.
 * {@snippet :
 * import java.util.List;
 * import java.util.UUID;
 * import com.approok.cache.CacheSnapshots;
 * import com.approok.cache.query.aggregate.AggregateLimits;
 * import com.approok.cache.query.expr.CacheQuery;
 * import com.approok.cache.snapshot.SnapshotRow;
 *
 * static void countRows(CacheSnapshots snapshots, String scope, String target,
 *                       List<SnapshotRow> completeRows) {
 *     String generation = UUID.randomUUID().toString();
 *     snapshots.begin(scope, target, null, generation).onComplete(begin -> {
 *         if (begin.failed()) {
 *             snapshots.cancelBegin(scope, target, null, generation).onFailure(System.err::println);
 *             System.err.println(begin.cause());
 *             return;
 *         }
 *         var ticket = begin.result();
 *         snapshots.publish(ticket, completeRows).onComplete(publication -> {
 *             if (publication.failed()) {
 *                 snapshots.invalidate(ticket).onFailure(System.err::println);
 *                 System.err.println(publication.cause());
 *                 return;
 *             }
 *             snapshots.aggregate(publication.result(), CacheQuery.all().count(),
 *                     new AggregateLimits(), count -> {
 *                         if (count.succeeded()) System.out.println(count.result().value());
 *                         else System.err.println(count.cause());
 *                         snapshots.invalidate(ticket).onFailure(System.err::println);
 *                     });
 *         });
 *     });
 * }
 * }
 */
public final class CacheSnapshots implements AutoCloseable {
    /** Counts matches for a snapshot query under the supplied limits. */
    @FunctionalInterface interface Scanner {
        long scan(Map<Object, ?> rows, CacheQuery query, AggregateLimits limits, long started);
    }
    /** Tracks whether a snapshot is loading, publishing, failed, or ready. */
    private enum Status { LOADING, PUBLISHING, FAILED, READY }
    /** Identifies the node and connection responsible for a snapshot publication. */
    private record Owner(String nodeId, TCPMessageSocket socket) { }
    /** Tracks the ticket, owner, lifecycle, and published view for a snapshot generation. */
    private record State(SnapshotTicket ticket, SnapshotTicket beginExpected, Owner owner, Status status, View view) { }
    /** Stores a ready snapshot's rows and accounted memory use. */
    private static final class View {
        final ReadySnapshot handle; final Map<Object, ?> rows; final long bytes;
        int readers; boolean retired;
        View(ReadySnapshot handle, Decoded data) { this.handle = handle; rows = data.rows(); bytes = data.accountedBytes(); }
    }
    private final Caching caching;
    private final Scanner scanner;
    private final String incarnation = UUID.randomUUID().toString();
    private final Map<String, State> states = new HashMap<>();
    private final Map<TCPMessageSocket, ChannelFutureListener> watches = new IdentityHashMap<>();
    private long usedBytes;
    private int publications;
    private boolean closed;
    private final java.util.concurrent.atomic.AtomicInteger encoders = new java.util.concurrent.atomic.AtomicInteger();

    CacheSnapshots(Caching caching) { this(caching, new ScalarAggregateEvaluator()::evaluate); }
    CacheSnapshots(Caching caching, Scanner scanner) { this.caching = caching; this.scanner = scanner; }

    /**
     * Starts loading a scope on the target. A matching replacement removes the previous
     * ready view. Retry with exactly the same arguments to recover a lost acknowledgement
     * while that attempt is still current.
     * @param scopeKey application scope name
     * @param targetNodeId explicit target storing the view
     * @param expected current ticket to replace, or null to create an absent scope
     * @param generation caller's identifier for this load attempt
     * @return future yielding the new or recovered ticket
     */
    public Future<SnapshotTicket> begin(String scopeKey, String targetNodeId, SnapshotTicket expected, String generation) {
        try {
            Control control = new Control(VERSION, Operation.BEGIN, scopeKey, targetNodeId, expected, generation);
            validate(control);
            return map(request(TcpMessageCode.TCP_COM_SNAPSHOT_CONTROL, targetNodeId, encodeSmall(control), ControlReply.class, reply -> {
                version(reply.version()); ticket(reply.ticket());
                if (!scopeKey.equals(reply.ticket().scopeKey()) || !targetNodeId.equals(reply.ticket().targetNodeId())
                    || !generation.equals(reply.ticket().generation())) throw new SnapshotException(INVALID_RESPONSE);
            }), ControlReply::ticket);
        } catch (Exception error) { return Future.failedFuture(error); }
    }

    /**
     * Copies and sends a complete row set for atomic publication. Timeout leaves the outcome
     * unknown. Count only using a ready handle returned by successful publication.
     * @param ticket current loading ticket
     * @param completeRows entire source set with unique keys
     * @return future yielding the ready handle after the target installs the view
     */
    public Future<ReadySnapshot> publish(SnapshotTicket ticket, List<SnapshotRow> completeRows) {
        boolean acquired = false;
        try {
            ticket(ticket);
            SnapshotPolicy policy = policy();
            for (;;) {
                int count = encoders.get();
                if (count >= policy.getMaxConcurrentPublishes()) throw new SnapshotException(BUSY);
                if (encoders.compareAndSet(count, count + 1)) { acquired = true; break; }
            }
            byte[] payload = encodePublish(ticket, completeRows, policy);
            return map(request(TcpMessageCode.TCP_COM_SNAPSHOT_PUBLISH, ticket.targetNodeId(), payload, PublishReply.class, reply -> {
                version(reply.version()); ready(reply.snapshot());
                if (!ticket.equals(reply.snapshot().ticket())) throw new SnapshotException(INVALID_RESPONSE);
            }), PublishReply::snapshot);
        } catch (Exception error) { return Future.failedFuture(error); }
        finally { if (acquired) encoders.decrementAndGet(); }
    }

    /**
     * Drops the view belonging to a current ticket. A delayed invalidation cannot remove a
     * newer generation.
     * @param ticket identity to invalidate
     * @return future for the cleanup outcome
     */
    public Future<Void> invalidate(SnapshotTicket ticket) {
        try {
            ticket(ticket);
            Control control = new Control(VERSION, Operation.INVALIDATE, ticket.scopeKey(), ticket.targetNodeId(), ticket, null);
            return map(request(TcpMessageCode.TCP_COM_SNAPSHOT_CONTROL, ticket.targetNodeId(), encodeSmall(control), ControlReply.class, reply -> {
                version(reply.version());
                if (!ticket.equals(reply.ticket())) throw new SnapshotException(INVALID_RESPONSE);
            }), ignored -> null);
        } catch (Exception error) { return Future.failedFuture(error); }
    }

    /**
     * Cancels a current begin attempt even if its acknowledgement was lost.
     * @param scopeKey original scope
     * @param targetNodeId original target
     * @param expected original expected ticket, possibly null
     * @param generation original load attempt identifier
     * @return future for the cleanup outcome
     */
    public Future<Void> cancelBegin(String scopeKey, String targetNodeId, SnapshotTicket expected, String generation) {
        try {
            Control control = new Control(VERSION, Operation.CANCEL_BEGIN, scopeKey, targetNodeId, expected, generation);
            validate(control);
            return map(request(TcpMessageCode.TCP_COM_SNAPSHOT_CONTROL, targetNodeId, encodeSmall(control), ControlReply.class, reply -> {
                version(reply.version());
                if (reply.ticket() != null) throw new SnapshotException(INVALID_RESPONSE);
            }), ignored -> null);
        } catch (Exception error) { return Future.failedFuture(error); }
    }

    /**
     * Scans the acknowledged view on its target and checks that the same identity remains
     * current before completing a successful result.
     * @param snapshot ready handle returned by publication
     * @param query scalar count descriptor
     * @param limits requested work budgets
     * @param handler non-null callback receiving the count or failure
     */
    public void aggregate(ReadySnapshot snapshot, CacheQuery query, AggregateLimits limits,
                          Handler<AsyncResult<SnapshotCount>> handler) {
        Future<SnapshotCount> result;
        try {
            Query request = new Query(VERSION, snapshot, query, limits); validate(request);
            var op = query.getAggregation().getOp();
            result = request(TcpMessageCode.TCP_COM_SNAPSHOT_AGGREGATE, snapshot.ticket().targetNodeId(), encodeSmall(request),
                SnapshotCount.class, reply -> {
                    version(reply.protocolVersion()); ready(reply.snapshot());
                    if (!snapshot.equals(reply.snapshot()) || reply.op() != op || reply.value() < 0)
                        throw new SnapshotException(INVALID_RESPONSE);
                });
        } catch (Exception error) { result = Future.failedFuture(error); }
        result.onComplete(handler);
    }

    private static <A, B> Future<B> map(Future<A> source, java.util.function.Function<A, B> convert) {
        Promise<B> result = Promise.promise();
        source.onComplete(reply -> {
            if (reply.failed()) result.tryFail(reply.cause());
            else if (reply.succeeded()) {
                try { result.tryComplete(convert.apply(reply.result())); } catch (Exception error) { result.tryFail(error); }
            }
        });
        return result.future();
    }

    private <T> Future<T> request(int code, String target, byte[] bytes, Class<T> responseType, Consumer<T> validate) {
        Promise<T> result = Promise.promise(); Buffer payload = null;
        Handler<AsyncResult<Buffer>> decode = reply -> {
            if (reply.failed()) { result.tryFail(reply.cause()); return; }
            if (!reply.succeeded()) return;
            Buffer response = reply.result();
            try {
                T value = decodeSmall(response, responseType); validate.accept(value); result.tryComplete(value);
            } catch (Exception invalid) { result.tryFail(new SnapshotException(INVALID_RESPONSE)); }
            finally { if (response != null) response.release(); }
        };
        try {
            synchronized (this) { if (closed) throw new SnapshotException(CLOSED); }
            payload = Buffer.buffer(bytes);
            if (target.equals(caching.getContext().id())) process(code, payload, new Owner(target, null), decode);
            else {
                var cluster = caching.getCluster();
                var node = cluster == null ? null : cluster.getNodeById(target);
                if (node == null) throw new SnapshotException(NO_TARGET);
                cluster.getCommunicationSpi().send(node, new TCPMessage(payload).setCode(code), reply -> {
                    if (reply.failed()) { result.tryFail(reply.cause()); return; }
                    if (!reply.succeeded()) return;
                    Buffer response = reply.getPayload();
                    if (!target.equals(reply.getNodeId())) {
                        if (response != null) response.release(); result.tryFail(new SnapshotException(INVALID_RESPONSE));
                    } else decode.handle(Future.succeededFuture(response));
                });
            }
        } catch (Exception error) { result.tryFail(error); }
        finally { if (payload != null) payload.release(); }
        return result.future();
    }

    /**
     * Called by current-cluster-socket dispatch. The reply buffer is owned by its receiver.
     *
     * @param message message to process
     * @param handler callback that receives the buffer result or a reported failure
     */
    public void receive(AbstractInteractMessage message, Handler<AsyncResult<Buffer>> handler) {
        Buffer payload = null;
        try { payload = message.getPayload(); process(message.getCode(), payload,
            new Owner(message.getNodeId(), (TCPMessageSocket) message.getSocket()), handler); }
        catch (Exception error) { handler.handle(Future.failedFuture(error)); }
        finally { if (payload != null) payload.release(); }
    }

    private void process(int code, Buffer payload, Owner owner, Handler<AsyncResult<Buffer>> handler) {
        Promise<Buffer> result = Promise.promise(); result.onComplete(handler);
        try {
            if (code == TcpMessageCode.TCP_COM_SNAPSHOT_CONTROL) {
                Control control = decodeSmall(payload, Control.class); validate(control);
                SnapshotTicket answer;
                synchronized (this) {
                    requireAuthority(control.targetNodeId());
                    State current = states.get(control.scopeKey());
                    if (control.operation() == Operation.BEGIN) answer = begin(control, current, owner);
                    else if (control.operation() == Operation.CANCEL_BEGIN) {
                        if (current != null) {
                            if (!current.ticket().generation().equals(control.generation())
                                || !Objects.equals(current.beginExpected(), control.expected())
                                || !Objects.equals(current.owner().nodeId(), owner.nodeId())) throw new SnapshotException(STALE);
                            states.remove(control.scopeKey()); retire(current.view()); pruneWatches();
                        }
                        answer = null;
                    }
                    else {
                        requireTicket(control.expected(), current);
                        states.remove(control.scopeKey()); retire(current.view()); pruneWatches(); answer = control.expected();
                    }
                }
                result.tryComplete(Buffer.buffer(encodeSmall(new ControlReply(VERSION, answer))));
            } else if (code == TcpMessageCode.TCP_COM_SNAPSHOT_PUBLISH) publish(payload, result);
            else if (code == TcpMessageCode.TCP_COM_SNAPSHOT_AGGREGATE) {
                Query query = decodeSmall(payload, Query.class); validate(query); aggregate(query, result);
            } else throw new SnapshotException(INVALID_REQUEST);
        } catch (Exception error) { result.tryFail(error); }
    }

    private SnapshotTicket begin(Control request, State current, Owner owner) {
        if (owner.socket() != null && (!owner.socket().isActive() || owner.socket().closeFuture().isDone()))
            throw new SnapshotException(STALE);
        // Deduplicate only the current begin, not historical operations. A lost BEGIN ACK can be recovered.
        if (current != null && current.ticket().generation().equals(request.generation())
            && Objects.equals(current.beginExpected(), request.expected()) && current.owner().equals(owner)) return current.ticket();
        if (current == null) {
            if (request.expected() != null) throw new SnapshotException(STALE);
            if (states.size() >= policy().getMaxSnapshots()) throw new SnapshotException(CAPACITY);
        } else {
            requireTicket(request.expected(), current);
            if (current.ticket().generation().equals(request.generation())) throw new SnapshotException(INVALID_REQUEST);
        }
        SnapshotTicket ticket = new SnapshotTicket(request.scopeKey(), request.targetNodeId(), incarnation,
            UUID.randomUUID().toString(), request.generation());
        states.put(request.scopeKey(), new State(ticket, request.expected(), owner, Status.LOADING, null));
        if (current != null) retire(current.view());
        watch(owner); pruneWatches();
        return ticket;
    }

    private void publish(Buffer payload, Promise<Buffer> result) {
        PublishHeader header = header(payload);
        SnapshotPolicy policy = policy();
        if (payload.length() > policy.getMaxSerializedBytes()) throw new SnapshotException(CAPACITY);
        long reservation;
        try { reservation = Math.addExact(policy.getMaxSnapshotBytes(), 2L * payload.length()); }
        catch (ArithmeticException overflow) { throw new SnapshotException(CAPACITY); }
        State pending;
        synchronized (this) {
            requireAuthority(header.ticket().targetNodeId());
            State state = states.get(header.ticket().scopeKey()); requireTicket(header.ticket(), state);
            if (state.status() != Status.LOADING) throw new SnapshotException(NOT_READY);
            if (publications >= policy.getMaxConcurrentPublishes()) throw new SnapshotException(BUSY);
            if (reservation > policy.getMaxTotalBytes() - usedBytes) throw new SnapshotException(CAPACITY);
            pending = new State(state.ticket(), state.beginExpected(), state.owner(), Status.PUBLISHING, null);
            states.put(state.ticket().scopeKey(), pending); usedBytes += reservation; publications++;
        }
        long started = System.nanoTime();
        java.util.concurrent.atomic.AtomicBoolean released = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            byte[] frozen = payload.getBytes();
            caching.getContext().runOnWorker(ignored -> {
                Buffer response = null; Throwable failure = null;
                try {
                    synchronized (this) { requirePending(pending); }
                    Decoded decoded = decodeRows(frozen, policy, started);
                    ReadySnapshot ready = new ReadySnapshot(pending.ticket(), UUID.randomUUID().toString());
                    // Prepare the ACK before committing, so encoding failure cannot create an unacknowledgeable publication.
                    response = Buffer.buffer(encodeSmall(new PublishReply(VERSION, ready)));
                    synchronized (this) {
                        requirePending(pending);
                        View view = new View(ready, decoded);
                        states.put(pending.ticket().scopeKey(), new State(pending.ticket(), pending.beginExpected(), pending.owner(), Status.READY, view));
                        usedBytes += view.bytes;
                        finishPublication(pending, reservation, released);
                    }
                } catch (Exception error) { failure = error; }
                finally { finishPublication(pending, reservation, released); }
                if (failure != null) { if (response != null) response.release(); result.tryFail(failure); }
                else result.tryComplete(response);
            });
        } catch (Exception error) { finishPublication(pending, reservation, released); result.tryFail(error); }
    }

    private synchronized void finishPublication(State pending, long reservation, java.util.concurrent.atomic.AtomicBoolean released) {
        if (!released.compareAndSet(false, true)) return;
        usedBytes -= reservation; publications--;
        if (states.get(pending.ticket().scopeKey()) == pending)
            states.put(pending.ticket().scopeKey(), new State(pending.ticket(), pending.beginExpected(), pending.owner(), Status.FAILED, null));
    }
    private void requirePending(State pending) {
        requireAuthority(pending.ticket().targetNodeId());
        requireLiveOwner(pending);
        if (states.get(pending.ticket().scopeKey()) != pending) throw new SnapshotException(STALE);
    }

    private void aggregate(Query query, Promise<Buffer> result) {
        View view;
        synchronized (this) { view = requireReady(query.snapshot()); view.readers++; }
        try {
            AggregateLimits limits = query.limits().boundedBy(caching.getContext().getAppRookConfig().getCacheAggregateLimits());
            long started = System.nanoTime();
            caching.aggregates().onWorker(() -> {
                synchronized (this) { if (requireReady(query.snapshot()) != view) throw new SnapshotException(STALE); }
                long value = scanner.scan(view.rows, query.query(), limits, started);
                synchronized (this) { if (requireReady(query.snapshot()) != view) throw new SnapshotException(STALE); }
                return new SnapshotCount(VERSION, view.handle, query.query().getAggregation().getOp(), value);
            }, reply -> {
                release(view);
                if (reply.failed()) result.tryFail(reply.cause());
                else if (reply.succeeded()) {
                    try { result.tryComplete(Buffer.buffer(encodeSmall(reply.result()))); }
                    catch (Exception error) { result.tryFail(error); }
                }
            });
        } catch (Exception error) { release(view); result.tryFail(error); }
    }
    private View requireReady(ReadySnapshot handle) {
        requireAuthority(handle.ticket().targetNodeId());
        State state = states.get(handle.ticket().scopeKey()); requireTicket(handle.ticket(), state);
        requireLiveOwner(state);
        if (state.status() != Status.READY) throw new SnapshotException(NOT_READY);
        if (!state.view().handle.equals(handle)) throw new SnapshotException(STALE);
        return state.view();
    }
    private void requireTicket(SnapshotTicket ticket, State state) {
        if (ticket == null || state == null || !ticket.incarnation().equals(incarnation) || !ticket.equals(state.ticket()))
            throw new SnapshotException(STALE);
    }
    private void requireAuthority(String target) {
        if (closed) throw new SnapshotException(CLOSED);
        if (!policy().isEnabled()) throw new SnapshotException(DISABLED);
        if (!caching.getContext().id().equals(target)) throw new SnapshotException(STALE);
    }
    private SnapshotPolicy policy() { return caching.getContext().getAppRookConfig().getCacheSnapshotPolicy().copy(); }
    private void requireLiveOwner(State state) {
        TCPMessageSocket socket = state.owner().socket();
        if (socket != null && (!socket.isActive() || socket.closeFuture().isDone())) throw new SnapshotException(STALE);
    }
    private void watch(Owner owner) {
        if (owner.socket() == null || watches.containsKey(owner.socket())) return;
        ChannelFutureListener listener = ignored -> ownerDisconnected(owner.nodeId(), owner.socket());
        watches.put(owner.socket(), listener); owner.socket().closeFuture().addListener(listener);
    }
    private void pruneWatches() {
        var iterator = watches.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (states.values().stream().noneMatch(state -> state.owner().socket() == entry.getKey())) {
                entry.getKey().closeFuture().removeListener(entry.getValue()); iterator.remove();
            }
        }
    }
    private synchronized void ownerDisconnected(String nodeId, TCPMessageSocket socket) {
        removeOwners(state -> Objects.equals(nodeId, state.owner().nodeId()) && state.owner().socket() == socket);
    }
    /** Existing topology events also fence disconnected/replaced owners; no polling or expiry machinery. */
    synchronized void ownerChanged(String nodeId, TCPMessageSocket currentSocket, boolean left) {
        removeOwners(state -> state.owner().socket() != null && Objects.equals(nodeId, state.owner().nodeId())
            && (left || state.owner().socket() != currentSocket));
    }
    private void removeOwners(java.util.function.Predicate<State> predicate) {
        var iterator = states.values().iterator();
        while (iterator.hasNext()) {
            State state = iterator.next();
            if (predicate.test(state)) { iterator.remove(); retire(state.view()); }
        }
        pruneWatches();
    }
    private void retire(View view) {
        if (view == null) return;
        view.retired = true;
        if (view.readers == 0) usedBytes -= view.bytes;
    }
    private synchronized void release(View view) {
        if (--view.readers == 0 && view.retired) usedBytes -= view.bytes;
    }
    synchronized long accountedBytes() { return usedBytes; }
    synchronized int activePublications() { return publications; }
    synchronized int slotCount() { return states.size(); }
    @Override public synchronized void close() {
        if (closed) return;
        closed = true; states.values().forEach(state -> retire(state.view())); states.clear(); pruneWatches();
    }
}
