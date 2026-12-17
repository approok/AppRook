package com.approok.web.http;

import com.approok.core.traffic.TrafficDiagnostics.Protocol;

import java.net.ConnectException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

import com.approok.core.socket.AbstractServer;
import com.approok.web.app.GatewayApplication;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.client.HttpProxyClientPool;
import com.approok.web.http.client.HttpClientHandlerAdapter;

import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.ScheduledFuture;

/** One exchange at a time; all exchange state belongs to the downstream event loop. */
public class HttpProxySourceHandlerAdapter extends ChannelInboundHandlerAdapter {
    private static final int DEFAULT_MAX_QUEUED_FRAMES = 2048;
    private static final long BYTES_PER_QUEUED_FRAME = GatewayConfig.DEFAULT_MAX_REQUEST_BODY_BYTES / DEFAULT_MAX_QUEUED_FRAMES;
    private static final String STREAM_HANDLER = "gatewayResponseStream";
    private final AbstractServer<HttpMessageSocket<HttpRequest>> server;
    private final HttpServerConfig config;
    private final GatewayConfig gatewayConfig;
    private final HttpProxyClientPool client;
    private final Predicate<HttpEndpoint> catalogContains;
    private final long maxRequestBodyBytes;
    private final long maxQueuedFrames;
    private Channel source;
    private Exchange current;
    private boolean closing;

    /**
     * State for one downstream request and its upstream exchange, retained until completion or cancellation.
     */
    private static final class Exchange {
        final HttpRequest request;
        boolean downstreamKeepAlive;
        final List<HttpObject> frames = new ArrayList<>();
        final Set<HttpEndpoint> excluded = new HashSet<>();
        HttpEndpoint endpoint;
        HttpMessageSocket<HttpServerResponse> socket;
        HttpProxyClientPool.Acquisition acquisition;
        HttpEndpointHealth.Permit healthPermit;
        HttpProxyClientPool.EndpointAssignment assignment;
        boolean upstreamWriteStarted, spareCapacityOnly;

        void endAssignment() {
            if (assignment != null) {
                assignment.close();
                assignment = null;
            }
        }
        ScheduledFuture<?> deadline, responseTimer;
        long bytes;
        int attempt, retries, reroutes, pendingWrites;
        boolean terminal, requestComplete, responseStarted, responseEnded, endFlushed;
        boolean upstreamKeepAlive, readPending, informational;
        Exchange(HttpRequest request) {
            this.request = request;
            request.beginProxyExchange();
            downstreamKeepAlive = request.isKeepAlive();
        }

        boolean responseFlushed() { return endFlushed && pendingWrites == 0; }
    }

    /**
     * Creates a HTTP proxy source handler adapter with the supplied server, configuration, gateway configuration and client.
     *
     * @param server server for this operation
     * @param config settings to use
     * @param gatewayConfig gateway configuration for this operation
     * @param client client for this operation
     */
    public HttpProxySourceHandlerAdapter(AbstractServer<HttpMessageSocket<HttpRequest>> server,
            HttpServerConfig config, GatewayConfig gatewayConfig, HttpProxyClientPool client) {
        this.server = Objects.requireNonNull(server);
        this.config = Objects.requireNonNull(config);
        this.gatewayConfig = Objects.requireNonNull(gatewayConfig);
        this.maxRequestBodyBytes = gatewayConfig.getMaxRequestBodyBytes();
        // Scale the frame budget for larger uploads while still bounding tiny or empty chunks.
        this.maxQueuedFrames = Math.max(DEFAULT_MAX_QUEUED_FRAMES, Math.ceilDiv(maxRequestBodyBytes, BYTES_PER_QUEUED_FRAME));
        this.client = Objects.requireNonNull(client);
        catalogContains = server.getContext() instanceof GatewayApplication gateway ? gateway.getRouteTable()::containsEndpoint : null;
    }
    /** {@return the server} */
    public HttpProxyServer getServer() { return (HttpProxyServer) server; }

    @Override
    public void channelActive(ChannelHandlerContext ctx) {
        source = ctx.channel();
        source.config().setAutoRead(false);
        ctx.read();
    }
    boolean acceptsRequestHead() {
        return !closing && (current == null || (current.downstreamKeepAlive && current.responseFlushed()));
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        try {
            if (closing || !source.isActive()) return;
            if (!(msg instanceof HttpObject object) || !object.decoderResult().isSuccess()) {
                fail(current, HttpResponseStatus.BAD_REQUEST);
                return;
            }
            boolean first = msg instanceof HttpRequest;
            if (first) {
                if (current != null) {
                    if (!acceptsRequestHead()) {
                        fail(current, HttpResponseStatus.BAD_REQUEST);
                        return;
                    }
                    // The peer can finish reading before our upstream read batch completes.
                    // Discard that lease instead of returning it with callbacks still outstanding.
                    finish(current, false);
                }
                HttpRequest request = (HttpRequest) msg;
                request.setChannelContext(ctx);
                request.initConnection();
                current = new Exchange(request);
                Exchange e = current;
                if (server.getContext() instanceof GatewayApplication gateway) {
                    var documentation = GatewayDocumentation.response(request, gateway, gatewayConfig, config.getRootPath());
                    if (documentation != null) {
                        closing = true;
                        finish(e, false);
                        source.writeAndFlush(documentation).addListener(ChannelFutureListener.CLOSE);
                        return;
                    }
                }
                long timeout = client.getConfig().getRequestTimeout();
                if (timeout > 0) e.deadline = source.eventLoop().schedule(
                        () -> fail(e, HttpResponseStatus.GATEWAY_TIMEOUT), timeout, TimeUnit.MILLISECONDS);
                try {
                    request.setUri(com.approok.web.http.route.HttpRouteMatcher.stripGatewayPrefix(
                            request.uri(), config.getRootPath()));
                } catch (IllegalArgumentException invalidPath) {
                    fail(e, HttpResponseStatus.BAD_REQUEST);
                    return;
                }
            }
            Exchange e = current;
            if (!valid(e)) return;
            e.frames.add(ReferenceCountUtil.retain(object));
            if (object instanceof HttpContent content) e.bytes += content.content().readableBytes();
            if (e.frames.size() > maxQueuedFrames || e.bytes > maxRequestBodyBytes) {
                fail(e, HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE);
                return;
            }
            if (msg instanceof LastHttpContent) e.requestComplete = true;
            if (first) route(e);
            else acquireIfReady(e);
        } catch (Exception failure) {
            fail(current, HttpResponseStatus.BAD_GATEWAY);
        } finally {
            ReferenceCountUtil.release(msg);
        }
    }
    @Override
    public void channelReadComplete(ChannelHandlerContext ctx) {
        // Continue observing FIN/RST during an exchange. Any pipelined request is
        // rejected in channelRead instead of accumulating another request body.
        if (!closing && source.isActive()) ctx.read();
    }
    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        closing = true;
        finish(current, false);
        super.channelInactive(ctx);
    }
    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) { finish(current, false); }
    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        closing = true;
        finish(current, false);
        ctx.close();
    }
    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object event) throws Exception {
        if (event instanceof io.netty.handler.timeout.IdleStateEvent && current == null) ctx.close();
        else super.userEventTriggered(ctx, event);
    }
    @Override
    public void channelWritabilityChanged(ChannelHandlerContext ctx) throws Exception {
        maybeRead(current);
        super.channelWritabilityChanged(ctx);
    }

    private void route(Exchange e) {
        AtomicBoolean answered = new AtomicBoolean();
        try {
            getServer().requestHandler().handler(e.request, source, Set.copyOf(e.excluded), result -> onSource(() -> {
                if (!valid(e) || !answered.compareAndSet(false, true)) return;
                if (result.failed()) {
                    if (result.cause() instanceof HttpProxyRootException root) {
                        fail(e, HttpResponseStatus.OK, root.getMessage());
                    } else if (result.cause() instanceof HttpProxyRoutingException routing) {
                        fail(e, routing.status(), routing.getMessage(), routing.allowedMethods());
                    } else {
                        fail(e, result.cause() instanceof HttpProxyResourceNotFoundException
                                ? HttpResponseStatus.NOT_FOUND : HttpResponseStatus.BAD_GATEWAY);
                    }
                    return;
                }
                e.endpoint = result.result();
                if (e.endpoint == null || e.excluded.contains(e.endpoint)) {
                    fail(e, HttpResponseStatus.SERVICE_UNAVAILABLE);
                    return;
                }
                e.assignment = client.beginAssignment(e.endpoint, e.request.hasRouteReservation() ? catalogContains : null);
                acquireIfReady(e);
            }));
        } catch (Exception failure) {
            fail(e, HttpResponseStatus.BAD_GATEWAY);
        }
    }
    private void acquireIfReady(Exchange e) {
        if (!valid(e) || !e.requestComplete || e.endpoint == null || e.acquisition != null || e.socket != null) return;
        e.healthPermit = client.health().tryAcquire(e.endpoint);
        if (e.healthPermit == null) {
            reroute(e, HttpResponseStatus.SERVICE_UNAVAILABLE);
            return;
        }
        int attempt = ++e.attempt;
        e.acquisition = client.acquireCancellable(e.endpoint, !e.spareCapacityOnly);
        e.acquisition.future().onComplete(result -> onSource(() -> {
            if (!valid(e) || e.attempt != attempt) {
                if (result.succeeded()) client.invalidate(result.result());
                return;
            }
            e.acquisition = null;
            if (result.failed()) {
                completeHealth(e, !client.isClosed() && isEndpointFailure(result.cause()) ? -1 : 0);
                if (!e.upstreamWriteStarted && gatewayConfig.isRerouteOnEndpointQueueFull()
                        && result.cause() instanceof HttpProxyClientPool.PoolOverloadedException full && full.isEndpointOnly()) {
                    e.spareCapacityOnly = true;
                    reroute(e, HttpResponseStatus.SERVICE_UNAVAILABLE);
                } else if (isRefused(result.cause())) reroute(e, statusFor(result.cause()));
                else fail(e, statusFor(result.cause()));
                return;
            }
            e.socket = result.result();
            installStream(e, attempt, e.socket);
        }, () -> { if (result.succeeded()) client.invalidate(result.result()); }));
    }

    private void reroute(Exchange e, HttpResponseStatus exhausted) {
        if (e.reroutes++ >= 3) { fail(e, exhausted); return; }
        e.endAssignment();
        e.request.detachRouteReservation(false).run();
        e.excluded.add(e.endpoint);
        e.endpoint = null;
        route(e);
    }

    private void installStream(Exchange e, int attempt, HttpMessageSocket<HttpServerResponse> socket) {
        socket.eventLoop().execute(() -> {
            if (!socket.isActive()) { onSource(() -> upstreamFailed(e, attempt, socket)); return; }
            socket.config().setAutoRead(false);
            ChannelHandlerContext legacy = socket.pipeline().context(HttpClientHandlerAdapter.class);
            ChannelInboundHandlerAdapter stream = new ChannelInboundHandlerAdapter() {
                @Override public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    onSource(() -> receive(e, attempt, socket, msg), () -> ReferenceCountUtil.release(msg));
                }
                @Override public void channelReadComplete(ChannelHandlerContext ctx) {
                    onSource(() -> {
                        if (!validAttempt(e, attempt, socket)) return;
                        e.readPending = false;
                        cancelResponseTimer(e);
                        maybeRead(e);
                    });
                }
                @Override public void channelInactive(ChannelHandlerContext ctx) throws Exception {
                    onSource(() -> {
                        if (validAttempt(e, attempt, socket) && e.responseEnded) {
                            e.upstreamKeepAlive = false;
                            e.readPending = false;
                            maybeRead(e);
                        } else upstreamFailed(e, attempt, socket);
                    });
                    super.channelInactive(ctx);
                }
                @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable failure) {
                    onSource(() -> upstreamFailed(e, attempt, socket, statusFor(failure)));
                }
            };
            if (legacy == null) socket.pipeline().addLast(STREAM_HANDLER, stream);
            else socket.pipeline().addBefore(legacy.name(), STREAM_HANDLER, stream);
            onSource(() -> {
                if (validAttempt(e, attempt, socket)) forward(e, attempt, socket);
                else client.invalidate(socket);
            }, () -> client.invalidate(socket));
        });
    }

    private void forward(Exchange e, int attempt, HttpMessageSocket<HttpServerResponse> socket) {
        for (HttpObject frame : List.copyOf(e.frames)) {
            if (!validAttempt(e, attempt, socket)) return;
            Object outbound;
            if (frame instanceof HttpRequest request) {
                DefaultHttpRequest copy = new DefaultHttpRequest(request.protocolVersion(), request.method(), request.uri());
                copy.headers().set(request.headers());
                stripConnectionHeaders(copy.headers());
                if (request.getServerTraceparent() != null) {
                    copy.headers().set(com.approok.core.telemetry.TraceContext.HEADER, request.getServerTraceparent());
                    copy.headers().remove("tracestate");
                }
                HttpUtil.setKeepAlive(copy, true);
                String host = e.endpoint.getHost();
                if (host.contains(":") && !host.startsWith("[")) host = "[" + host + "]";
                copy.headers().set(HttpHeaderNames.HOST, host + ":" + e.endpoint.getPort());
                outbound = copy;
            } else if (frame instanceof HttpContent content) {
                // A replay must not share a reader index with the previous write.
                outbound = content.retainedDuplicate();
            } else continue;
            String targetNodeId = frame instanceof HttpRequest ? e.endpoint.targetNodeId() : null;
            e.upstreamWriteStarted = true;
            socket.write(outbound).addListener(f -> {
                if (!f.isSuccess()) {
                    onSource(() -> upstreamFailed(e, attempt, socket));
                } else if (targetNodeId != null) {
                    var runtime = server.getContext();
                    runtime.trafficDiagnostics().record(runtime.id(), targetNodeId, Protocol.HTTP, 1);
                }
            });
        }
        socket.flush();
        maybeRead(e);
    }

    /** Owns msg, including callbacks that arrive after timeout, cancellation or retry. */
    private void receive(Exchange e, int attempt, HttpMessageSocket<HttpServerResponse> socket, Object msg) {
        try {
            if (!validAttempt(e, attempt, socket)) return;
            if (!(msg instanceof HttpObject object) || !object.decoderResult().isSuccess()) {
                completeHealth(e, -1);
                fail(e, HttpResponseStatus.BAD_GATEWAY); return;
            }
            if (msg instanceof HttpResponse response) {
                if (e.responseStarted || response.status().code() == 101) {
                    completeHealth(e, -1);
                    fail(e, HttpResponseStatus.BAD_GATEWAY); return;
                }
                e.informational = response.status().code() < 200;
                DefaultHttpResponse head = new DefaultHttpResponse(e.request.protocolVersion(), response.status());
                head.headers().set(response.headers());
                stripConnectionHeaders(head.headers());
                stripUpstreamCorsHeaders(head.headers());
                stripCorsTrailerDeclarations(head.headers());
                if (!e.informational) {
                    e.responseStarted = true;
                    // WiLabs backends close non-200 replies, including older versions
                    // which omitted Connection: close. Never put those sockets back in the pool.
                    e.upstreamKeepAlive = response.status().code() == 200 && HttpUtil.isKeepAlive(response);
                    boolean hasBody = !e.request.method().name().equals("HEAD")
                            && response.status().code() != 204 && response.status().code() != 304;
                    if (e.request.protocolVersion().equals(HttpVersion.HTTP_1_0)) {
                        head.headers().remove(HttpHeaderNames.TRANSFER_ENCODING);
                        if (hasBody && !HttpUtil.isContentLengthSet(head)) e.downstreamKeepAlive = false;
                    } else if (hasBody && !HttpUtil.isContentLengthSet(head)) {
                        HttpUtil.setTransferEncodingChunked(head, true);
                    }
                    HttpUtil.setKeepAlive(head, e.downstreamKeepAlive);
                    releaseFrames(e); // no replay is possible after committing response headers
                }
                writeDownstream(e, head, false);
            }
            if (msg instanceof HttpContent content) {
                if (e.informational) {
                    if (msg instanceof LastHttpContent) {
                        e.informational = false;
                        writeDownstream(e, LastHttpContent.EMPTY_LAST_CONTENT, false);
                    }
                    return;
                }
                if (!e.responseStarted || e.responseEnded) {
                    completeHealth(e, -1);
                    fail(e, HttpResponseStatus.BAD_GATEWAY); return;
                }
                boolean last = content instanceof LastHttpContent;
                HttpContent outgoing;
                if (last) {
                    DefaultLastHttpContent tail = new DefaultLastHttpContent(content.content().retainedDuplicate());
                    tail.trailingHeaders().set(((LastHttpContent) content).trailingHeaders());
                    stripUpstreamCorsHeaders(tail.trailingHeaders());
                    outgoing = tail;
                    e.responseEnded = true;
                    completeHealth(e, 1);
                } else outgoing = new DefaultHttpContent(content.content().retainedDuplicate());
                writeDownstream(e, outgoing, last);
            }
        } finally { ReferenceCountUtil.release(msg); }
    }
    private void writeDownstream(Exchange e, Object msg, boolean last) {
        e.pendingWrites++;
        source.writeAndFlush(msg).addListener(f -> {
            e.pendingWrites--;
            if (!valid(e)) return;
            if (!f.isSuccess()) { finish(e, false); source.close(); return; }
            if (last) e.endFlushed = true;
            maybeRead(e);
        });
    }
    private void maybeRead(Exchange e) {
        if (!valid(e) || e.socket == null) return;
        if (e.responseEnded) {
            if (e.responseFlushed() && !e.readPending) {
                boolean keepAlive = e.downstreamKeepAlive;
                finish(e, e.upstreamKeepAlive);
                if (keepAlive) source.read(); else { closing = true; source.close(); }
            }
            return;
        }
        // One upstream read batch at a time. Do not accumulate more chunks while
        // downstream writes are pending or its high watermark has been reached.
        if (e.readPending || e.pendingWrites != 0 || !source.isWritable()) return;
        e.readPending = true;
        long timeout = e.responseStarted ? client.getConfig().getResponseBodyTimeout()
                : client.getConfig().getResponseTimeout();
        cancelResponseTimer(e);
        int attempt = e.attempt;
        HttpMessageSocket<HttpServerResponse> socket = e.socket;
        if (timeout > 0) e.responseTimer = source.eventLoop().schedule(
                () -> upstreamFailed(e, attempt, socket, HttpResponseStatus.GATEWAY_TIMEOUT), timeout, TimeUnit.MILLISECONDS);
        e.socket.read();
    }
    private void upstreamFailed(Exchange e, int attempt, HttpMessageSocket<HttpServerResponse> socket) {
        upstreamFailed(e, attempt, socket, HttpResponseStatus.BAD_GATEWAY);
    }
    private void upstreamFailed(Exchange e, int attempt, HttpMessageSocket<HttpServerResponse> socket,
            HttpResponseStatus status) {
        if (!validAttempt(e, attempt, socket)) return;
        completeHealth(e, client.isClosed() ? 0 : -1);
        if (!e.responseStarted && safeToRetry(e) && e.retries++ == 0) {
            e.socket = null;
            e.readPending = false;
            cancelResponseTimer(e);
            client.invalidate(socket);
            acquireIfReady(e);
        } else fail(e, status);
    }
    private static boolean safeToRetry(Exchange e) {
        return Set.of("GET", "HEAD", "OPTIONS", "TRACE").contains(e.request.method().name());
    }
    private static boolean isRefused(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof ConnectException && t.getMessage() != null
                    && t.getMessage().toLowerCase(java.util.Locale.ROOT).contains("refused")) return true;
        }
        return false;
    }
    static HttpResponseStatus statusFor(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof HttpProxyClientPool.PoolOverloadedException) return HttpResponseStatus.SERVICE_UNAVAILABLE;
            if (t instanceof TimeoutException || t instanceof io.netty.channel.ConnectTimeoutException
                    || t instanceof io.netty.handler.timeout.TimeoutException
                    || t instanceof io.netty.handler.ssl.SslHandshakeTimeoutException)
                return HttpResponseStatus.GATEWAY_TIMEOUT;
        }
        return HttpResponseStatus.BAD_GATEWAY;
    }
    private static boolean isEndpointFailure(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof HttpProxyClientPool.PoolOverloadedException
                    || t instanceof java.util.concurrent.CancellationException) return false;
            if (t instanceof HttpProxyClientPool.AcquisitionTimeoutException timeout) return timeout.wasConnecting();
        }
        return true;
    }
    private static void completeHealth(Exchange e, int outcome) {
        HttpEndpointHealth.Permit permit = e.healthPermit;
        e.healthPermit = null;
        if (permit == null) return;
        if (outcome > 0) permit.succeeded();
        else if (outcome < 0) permit.failed();
        else permit.cancelled();
    }
    private void fail(Exchange e, HttpResponseStatus status) {
        fail(e, status, status.reasonPhrase());
    }
    private void fail(Exchange e, HttpResponseStatus status, String message) {
        fail(e, status, message, Set.of());
    }
    private void fail(Exchange e, HttpResponseStatus status, String message, Set<String> allowedMethods) {
        if (closing || (e != null && !valid(e))) return;
        closing = true;
        boolean committed = e != null && e.responseStarted;
        finish(e, false);
        if (status.code() >= 500 && server.getContext().logger() != null) {
            server.getContext().logger().warn("[proxy] exchange failed status=" + status.code()
                    + " endpoint=" + (e == null ? "-" : e.endpoint)
                    + " responseStarted=" + committed);
        }
        if (source == null || !source.isActive()) return;
        // Once a response has started, a second HTTP response would corrupt it.
        if (committed) { source.close(); return; }
        DefaultFullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status,
                Unpooled.copiedBuffer(message == null ? status.reasonPhrase() : message,
                        java.nio.charset.StandardCharsets.UTF_8));
        HttpUtil.setContentLength(response, response.content().readableBytes());
        if (!allowedMethods.isEmpty()) response.headers().set(HttpHeaderNames.ALLOW,
                String.join(", ", new java.util.TreeSet<>(allowedMethods)));
        HttpUtil.setKeepAlive(response, false);
        source.writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
    }

    /** The only terminal transition; detach ownership before callbacks can run. */
    private void finish(Exchange e, boolean reusable) {
        if (e == null || e.terminal) return;
        e.terminal = true;
        e.endAssignment();
        if (current == e) current = null;
        if (e.deadline != null) e.deadline.cancel(false);
        completeHealth(e, 0);
        cancelResponseTimer(e);
        HttpProxyClientPool.Acquisition acquisition = e.acquisition;
        e.acquisition = null;
        if (acquisition != null) acquisition.cancel();
        releaseFrames(e);
        HttpMessageSocket<HttpServerResponse> socket = e.socket;
        e.socket = null;
        Runnable releaseRoute = e.request.detachRouteReservation(true);
        // On cancellation, do not acknowledge drain while upstream writes can still be queued.
        if (socket != null && !reusable) socket.closeFuture().addListener(closed -> releaseRoute.run());
        else releaseRoute.run();
        if (socket != null) {
            if (!reusable) client.invalidate(socket);
            else socket.eventLoop().execute(() -> {
                if (socket.pipeline().get(STREAM_HANDLER) != null) socket.pipeline().remove(STREAM_HANDLER);
                client.release(e.endpoint, socket);
            });
        }
    }
    private static void releaseFrames(Exchange e) {
        List<HttpObject> owned = new ArrayList<>(e.frames);
        e.frames.clear();
        e.bytes = 0;
        for (HttpObject frame : owned) ReferenceCountUtil.release(frame);
    }
    private static void cancelResponseTimer(Exchange e) {
        if (e.responseTimer != null) { e.responseTimer.cancel(false); e.responseTimer = null; }
    }
    private boolean valid(Exchange e) { return e != null && current == e && !e.terminal && source.isActive(); }
    private boolean validAttempt(Exchange e, int attempt, HttpMessageSocket<?> socket) {
        return valid(e) && e.attempt == attempt && e.socket == socket;
    }
    private void onSource(Runnable task) { onSource(task, () -> {}); }
    private void onSource(Runnable task, Runnable rejected) {
        try {
            if (source.eventLoop().inEventLoop()) task.run(); else source.eventLoop().execute(task);
        } catch (java.util.concurrent.RejectedExecutionException stopped) { rejected.run(); }
    }
    private static void stripUpstreamCorsHeaders(HttpHeaders headers) {
        for (String name : headers.names()) {
            if (isCorsField(name)) headers.remove(name);
        }
    }

    private static void stripCorsTrailerDeclarations(HttpHeaders headers) {
        List<String> declared = headers.getAll(HttpHeaderNames.TRAILER);
        if (declared.isEmpty()) return;

        var retained = new ArrayList<String>();
        for (String field : declared) {
            for (String value : field.split(",")) {
                String name = value.trim();
                if (!name.isEmpty() && !isCorsField(name)) retained.add(name);
            }
        }
        if (retained.isEmpty()) {
            headers.remove(HttpHeaderNames.TRAILER);
        } else {
            headers.set(HttpHeaderNames.TRAILER, String.join(", ", retained));
        }
    }

    private static boolean isCorsField(String name) {
        String prefix = "Access-Control-";
        return name.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static void stripConnectionHeaders(HttpHeaders headers) {
        for (String value : headers.getAll(HttpHeaderNames.CONNECTION)) {
            for (String name : value.split(",")) headers.remove(name.trim());
        }
        headers.remove(HttpHeaderNames.CONNECTION);
        headers.remove("Keep-Alive");
        headers.remove("Proxy-Connection");
    }
    /**
     * Closes the on flush.
     *
     * @param channel channel for this operation
     */
    public void closeOnFlush(Channel channel) {
        if (channel != null && channel.isActive()) channel.writeAndFlush(Unpooled.EMPTY_BUFFER)
                .addListener(ChannelFutureListener.CLOSE);
    }
}
