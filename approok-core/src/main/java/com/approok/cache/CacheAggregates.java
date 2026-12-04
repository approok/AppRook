package com.approok.cache;

import com.approok.cache.query.aggregate.*;
import com.approok.cache.query.eval.ScalarAggregateEvaluator;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.*;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.CacheMode;
import com.approok.core.type.TcpMessageCode;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import static com.approok.cache.query.aggregate.AggregateException.Code.*;

/** Scalar-only routing/admission on the existing worker and communication services. No read outbox. */
final class CacheAggregates {
    private final Caching caching;
    private final AtomicInteger active = new AtomicInteger();
    CacheAggregates(Caching caching) { this.caching = caching; }

    void execute(CacheWrapper<?> cache, CacheQuery query, AggregateOptions options,
            Handler<AsyncResult<ScalarAggregateResult>> handler) {
        Promise<ScalarAggregateResult> result = Promise.promise(); result.onComplete(handler);
        Buffer payload = null;
        try {
            Objects.requireNonNull(options);
            boolean local = cache.getConfig().getCacheMode() == CacheMode.LOCAL;
            String target = options.getTargetNodeId();
            boolean requirePrimary = !local && target == null;
            if (target == null) target = local ? caching.getContext().id() : cache.getPrimaryNodeId();
            if (target == null || (local && !target.equals(caching.getContext().id()))) throw new AggregateException(NO_TARGET);
            AggregateRequest request = new AggregateRequest(AggregateProtocol.VERSION, cache.getName(), target,
                    requirePrimary, query, options.getLimits());
            payload = AggregateProtocol.encodeRequest(request);
            // Freeze the query and options even for asynchronous local work.
            AggregateRequest frozen = AggregateProtocol.decodeRequest(payload);
            if (target.equals(caching.getContext().id())) evaluate(frozen, reply -> relay(result, reply));
            else {
                ClusterNode node = caching.getCluster().getNodeById(target);
                if (node == null) throw new AggregateException(NO_TARGET);
                TCPMessage message = new TCPMessage(payload).setCode(TcpMessageCode.TCP_COM_CACHE_AGGREGATE);
                caching.getCluster().getCommunicationSpi().send(node, message, reply -> {
                    if (reply.failed()) { result.tryFail(reply.cause()); return; }
                    if (!reply.succeeded()) return;
                    Buffer response = null;
                    try {
                        response = reply.getPayload();
                        ScalarAggregateResult value = AggregateProtocol.decodeResult(response);
                        if (!frozen.targetNodeId().equals(reply.getNodeId()) || value.op() != frozen.query().getAggregation().getOp()
                                || !frozen.targetNodeId().equals(value.evaluatedNodeId())) throw new AggregateException(INVALID_RESPONSE);
                        if (frozen.requirePrimary() && !Objects.equals(cache.getPrimaryNodeId(), frozen.targetNodeId()))
                            throw new AggregateException(STALE_TARGET);
                        result.tryComplete(value);
                    } catch (Exception error) { result.tryFail(error); }
                    finally { if (response != null) response.release(); }
                });
            }
        } catch (Exception error) { result.tryFail(error); }
        finally { if (payload != null) payload.release(); }
    }

    void receive(AbstractInteractMessage message, Handler<AsyncResult<ScalarAggregateResult>> handler) {
        Promise<ScalarAggregateResult> result = Promise.promise(); result.onComplete(handler);
        Buffer payload = null;
        try {
            payload = message.getPayload();
            AggregateRequest request = AggregateProtocol.decodeRequest(payload);
            evaluate(request, reply -> relay(result, reply));
        } catch (Exception error) { result.tryFail(error); }
        finally { if (payload != null) payload.release(); }
    }

    private void evaluate(AggregateRequest request, Handler<AsyncResult<ScalarAggregateResult>> handler) {
        Promise<ScalarAggregateResult> result = Promise.promise(); result.onComplete(handler);
        try {
            CacheWrapper<?> cache = requireStore(request);
            var config = caching.getContext().getAppRookConfig();
            AggregateLimits limits = request.limits().boundedBy(config.getCacheAggregateLimits());
            long started = System.nanoTime();
            onWorker(() -> {
                if (requireStore(request) != cache) throw new AggregateException(STALE_TARGET);
                long value = new ScalarAggregateEvaluator().evaluate(cache.store(), request.query(), limits, started);
                if (requireStore(request) != cache) throw new AggregateException(STALE_TARGET);
                return new ScalarAggregateResult(AggregateProtocol.VERSION, request.query().getAggregation().getOp(),
                        value, caching.getContext().id());
            }, reply -> relay(result, reply));
        } catch (Exception error) { result.tryFail(error); }
    }

    /** One admission pool for ordinary and immutable-view scalar scans; no additional worker queue. */
    <T> void onWorker(java.util.concurrent.Callable<T> action, Handler<AsyncResult<T>> handler) {
        Promise<T> result = Promise.promise(); result.onComplete(handler);
        java.util.concurrent.atomic.AtomicBoolean acquired = new java.util.concurrent.atomic.AtomicBoolean();
        Runnable release = () -> { if (acquired.compareAndSet(true, false)) active.decrementAndGet(); };
        try {
            for (;;) {
                int count = active.get();
                if (count >= caching.getContext().getAppRookConfig().getCacheAggregateMaxConcurrent()) throw new AggregateException(BUSY);
                if (active.compareAndSet(count, count + 1)) { acquired.set(true); break; }
            }
            caching.getContext().runOnWorker(ignored -> {
                T value = null; Throwable failure = null;
                try { value = action.call(); } catch (Exception error) { failure = error; }
                finally { release.run(); }
                if (failure != null) result.tryFail(failure); else result.tryComplete(value);
            });
        } catch (Exception error) { release.run(); result.tryFail(error); }
    }

    private CacheWrapper<?> requireStore(AggregateRequest request) {
        if (!caching.getContext().id().equals(request.targetNodeId())) throw new AggregateException(STALE_TARGET);
        WiCache<?> candidate = caching.getCache(request.cacheName());
        if (!(candidate instanceof CacheWrapper<?> cache) || cache.replicationDisposed || !caching.isStoreNode(cache))
            throw new AggregateException(NOT_STORE);
        if (request.requirePrimary() && (!Objects.equals(cache.getPrimaryNodeId(), request.targetNodeId()) || !cache.isPrimaryReady()))
            throw new AggregateException(STALE_TARGET);
        return cache;
    }

    private static <T> void relay(Promise<T> result, AsyncResult<T> reply) {
        if (reply.failed()) result.tryFail(reply.cause());
        else if (reply.succeeded()) result.tryComplete(reply.result());
    }
}
