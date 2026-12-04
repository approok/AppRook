package com.approok.web.http;

import java.util.ArrayDeque;
import java.util.Deque;

import com.approok.core.Context;
import com.approok.core.socket.http.HttpServerDiagnostics.Listener;
import com.approok.core.telemetry.RuntimeTracer;
import com.approok.core.telemetry.TraceContext;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.LastHttpContent;

/** Observes decoded HTTP requests and their outbound responses on one child channel. */
final class HttpRequestMeter extends ChannelDuplexHandler {
	private final Listener listener;
	private final Context runtime;
	private final RuntimeTracer.Kind kind;
	private final Deque<Exchange> pending = new ArrayDeque<>();
	private Exchange inbound;
	private Exchange response;

	HttpRequestMeter(Listener listener, Context runtime, RuntimeTracer.Kind kind) {
		this.listener = listener;
		this.runtime = runtime;
		this.kind = kind;
	}

	@Override
	public void channelRead(ChannelHandlerContext context, Object message) {
		if (message instanceof HttpRequest request) {
			var tracer = runtime.tracer();
			RuntimeTracer.Span span = null;
			if (tracer != null) {
				var parents = request.headers().getAll(TraceContext.HEADER);
				span = tracer.start(kind, request.method().name(), parents.size() == 1 ? parents.getFirst() : null);
			}
			inbound = new Exchange(listener.requestStarted(), span);
			pending.addLast(inbound);
			if (span != null && request instanceof com.approok.web.http.HttpRequest appRequest) {
				appRequest.setServerTraceparent(span.traceparent());
			}
		}
		String traceparent = inbound == null || inbound.span == null ? null : inbound.span.traceparent();
		try (var scope = TraceContext.enter(traceparent)) {
			context.fireChannelRead(message);
		} finally {
			if (message instanceof LastHttpContent) inbound = null;
		}
	}

	@Override
	public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
		if (message instanceof HttpResponse header) {
			int status = header.status().code();
			if (status < 200 && status != 101) {
				context.write(message, promise);
				return;
			}
			response = pending.pollFirst();
			if (response != null) response.status = status;
		}

		Exchange exchange = response;
		if (exchange == null || !(message instanceof HttpResponse || message instanceof HttpContent)) {
			context.write(message, promise);
			return;
		}
		boolean last = message instanceof LastHttpContent || exchange.status == 101;
		if (last) response = null;
		ChannelPromise observed = promise.unvoid();
		observed.addListener(result -> {
			if (!result.isSuccess()) exchange.abort();
			else if (last) exchange.complete();
		});
		context.write(message, observed);
	}

	@Override
	public void channelInactive(ChannelHandlerContext context) {
		inbound = null;
		if (response != null) {
			response.abort();
			response = null;
		}
		while (!pending.isEmpty()) pending.removeFirst().abort();
		context.fireChannelInactive();
	}

	/**
	 * Tracks request timing until the exchange completes or aborts.
	 */
	private final class Exchange {
		private final long startedAt;
		private final RuntimeTracer.Span span;
		private int status;
		private boolean settled;

		private Exchange(long startedAt, RuntimeTracer.Span span) {
			this.startedAt = startedAt;
			this.span = span;
		}

		void abort() {
			if (settled) return;
			settled = true;
			listener.requestAborted();
			if (span != null) span.end(true);
		}

		void complete() {
			if (settled) return;
			settled = true;
			listener.responseCompleted(status, startedAt);
			if (span != null) span.end(status >= 500);
		}
	}
}
