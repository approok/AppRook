package com.approok.observability;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.approok.core.Context;
import com.approok.core.app.WiApplication;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.RuntimeTracer;
import com.approok.core.telemetry.TraceContext;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.exporter.otlp.http.trace.OtlpHttpSpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.resources.Resource;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.export.BatchSpanProcessor;
import io.opentelemetry.sdk.trace.samplers.Sampler;

/**
 * Exports AppRook runtime traces to an OTLP/HTTP endpoint. Start it with {@link #start} to attach
 * it to a runtime. The adapter owns its OpenTelemetry SDK and begins shutdown when the runtime
 * event loop terminates.
 */
public final class OpenTelemetryTracingProvider implements RuntimeTracer, AutoCloseable {
    private static final Set<String> HTTP_METHODS = Set.of("GET", "HEAD", "POST", "PUT", "DELETE", "CONNECT", "OPTIONS", "TRACE", "PATCH");
    private static final TextMapGetter<String> HEADER = new TextMapGetter<>() {
        @Override public Iterable<String> keys(String header) { return List.of(TraceContext.HEADER); }
        @Override public String get(String header, String name) { return TraceContext.HEADER.equalsIgnoreCase(name) ? header : null; }
    };

    private final Context runtime;
    private final SdkTracerProvider provider;
    private final Tracer tracer;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CompletableResultCode shutdownComplete = new CompletableResultCode();

    private OpenTelemetryTracingProvider(Context runtime, SdkTracerProvider provider) {
        this.runtime = runtime;
        this.provider = provider;
        this.tracer = provider.get("com.approok.runtime");
    }

    /**
     * Installs tracing for the given runtime. Settings accept an OTLP/HTTP {@code endpoint}, a
     * {@code sampleRatio} for new traces, and an optional {@code serviceName} override.
     *
     * @param runtime the runtime that owns this component
     * @param settings the OTLP/HTTP exporter and sample settings
     * @return the tracing adapter, closed if the runtime is already stopping
     */
    public static OpenTelemetryTracingProvider start(Context runtime, JsonObject settings) {
        String endpoint = settings.getString("endpoint", "http://127.0.0.1:4318/v1/traces");
        String serviceName = settings.getString("serviceName", runtime.name());
        if (serviceName == null || serviceName.isBlank()) throw new IllegalArgumentException("tracingConfig.serviceName must not be blank");
        double sampleRatio = settings.getDouble("sampleRatio", 1.0);
        var sampler = Sampler.parentBased(Sampler.traceIdRatioBased(sampleRatio));
        var exporter = OtlpHttpSpanExporter.builder().setEndpoint(endpoint).setTimeout(Duration.ofSeconds(2)).build();
        var processor = BatchSpanProcessor.builder(exporter).setMaxQueueSize(1024).setMaxExportBatchSize(128)
                .setScheduleDelay(Duration.ofMillis(250)).setExporterTimeout(Duration.ofSeconds(2)).build();
        var sdk = SdkTracerProvider.builder().setSampler(sampler).addSpanProcessor(processor)
                .setResource(Resource.getDefault().merge(Resource.create(Attributes.of(AttributeKey.stringKey("service.name"), serviceName))))
                .build();
        var tracing = new OpenTelemetryTracingProvider(runtime, sdk);
        try {
            if (tracing.attach()) {
                runtime.getContextEventLoopGroup().terminationFuture().addListener(done -> tracing.close());
            } else {
                tracing.close();
            }
            return tracing;
        } catch (RuntimeException | Error failure) {
            tracing.close();
            throw failure;
        }
    }

    private boolean attach() {
        var stopping = new AtomicBoolean();
        if (runtime instanceof WiApplication application) {
            application.onStopping(() -> stopping.set(true));
        }
        // Runtime shutdown takes its tracer under the same monitor.
        synchronized (runtime) {
            if (stopping.get() || runtime.getContextEventLoopGroup().isShuttingDown()) return false;
            runtime.tracer(this);
            return true;
        }
    }

    @Override
    public RuntimeTracer.Span start(Kind kind, String operation, String parent) {
        if (closed.get()) return null;
        var span = tracer.spanBuilder(spanName(kind, operation))
                .setSpanKind(kind == Kind.EVENT_BUS ? SpanKind.CONSUMER : SpanKind.SERVER)
                .setParent(W3CTraceContextPropagator.getInstance().extract(io.opentelemetry.context.Context.root(),
                        TraceContext.normalize(parent), HEADER))
                .startSpan();
        var spanContext = span.getSpanContext();
        String traceparent = "00-" + spanContext.getTraceId() + "-" + spanContext.getSpanId() + "-" + spanContext.getTraceFlags().asHex();
        return new ExportedSpan(traceparent, span);
    }

    /**
     * Forces buffered spans to the exporter. Call from outside the event loop.
     *
     * @param timeout the longest time to wait for flush completion
     * @return whether the flush completed successfully before the timeout
     */
    public boolean flush(Duration timeout) {
        return provider.forceFlush().join(timeout.toMillis(), TimeUnit.MILLISECONDS).isSuccess();
    }

    @Override
    public void close() {
        shutdown();
    }

    @Override
    public void stop(Runnable whenStopped) {
        shutdown().whenComplete(whenStopped);
    }

    private CompletableResultCode shutdown() {
        if (closed.compareAndSet(false, true)) {
            try {
                synchronized (runtime) {
                    if (runtime.tracer() == this) runtime.tracer(null);
                }
            } finally {
                var stopping = provider.shutdown();
                stopping.whenComplete(() -> {
                    if (stopping.isSuccess()) shutdownComplete.succeed();
                    else shutdownComplete.fail();
                });
            }
        }
        return shutdownComplete;
    }

    private static String spanName(Kind kind, String operation) {
        if (kind == Kind.EVENT_BUS) return "eventbus receive";
        String method = HTTP_METHODS.contains(operation) ? operation : "HTTP";
        return kind == Kind.GATEWAY ? "gateway " + method : method;
    }

    /**
     * Adapts a recorded OpenTelemetry span and its propagated trace header to the AppRook tracing
     * interface.
     */
    private record ExportedSpan(String traceparent, io.opentelemetry.api.trace.Span span) implements RuntimeTracer.Span {
        @Override
        public void end(boolean failed) {
            if (failed) span.setStatus(StatusCode.ERROR);
            span.end();
        }
    }
}
