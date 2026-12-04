package com.approok.observability;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

import com.approok.core.Context;
import com.approok.core.eventbus.ConsumerDiagnostics;
import com.approok.core.eventbus.ConsumerDiagnostics.Metrics;
import com.approok.core.socket.http.HttpServerDiagnostics.ListenerSample;

/** Renders the node-local diagnostics as Prometheus text. */
final class PrometheusMetrics {

    private PrometheusMetrics() {}

    static String sample(Context context, Set<String> topics) {
        var text = new StringBuilder();
        var listeners = context.httpServerDiagnostics().sample(context.id(), null).listeners().stream()
                .map(listener -> new Series<>(httpLabels(listener), listener)).toList();
        appendHttp(text, listeners);
        if (!topics.isEmpty()) {
            var consumers = ConsumerDiagnostics.sample(context, null).bindings().stream()
                    .filter(binding -> topics.contains(binding.topic()))
                    .map(binding -> new Series<>(label("topic", binding.topic()) + ','
                            + label("consumer_id", binding.consumerId()), binding.metrics()))
                    .toList();
            appendEventBus(text, consumers);
        }
        return text.toString();
    }

    private static void appendHttp(StringBuilder text, List<Series<ListenerSample>> listeners) {
        counter(text, "approok_http_requests_total", "Decoded inbound HTTP requests.", listeners, ListenerSample::requests);
        counter(text, "approok_http_requests_completed_total", "HTTP requests with a completed response.",
                listeners, ListenerSample::completedRequests);
        counter(text, "approok_http_requests_aborted_total", "HTTP requests that ended before a complete response.",
                listeners, ListenerSample::abortedRequests);
        counter(text, "approok_http_response_duration_seconds_total", "Cumulative duration of completed HTTP responses in seconds.",
                listeners, listener -> listener.responseNanos() / 1_000_000_000.0);
        var responses = new ArrayList<Series<Long>>();
        for (var listener : listeners) {
            listener.value().statusCodes().forEach((code, count) -> responses.add(new Series<>(
                    listener.labels() + ',' + label("status_code", code.toString()), count)));
        }
        counter(text, "approok_http_responses_total", "Completed HTTP responses by status code.", responses, Function.identity());
    }

    private static void appendEventBus(StringBuilder text, List<Series<Metrics>> consumers) {
        counter(text, "approok_eventbus_messages_received_total", "Messages delivered to an EventBus consumer.",
                consumers, Metrics::received);
        counter(text, "approok_eventbus_messages_processed_total", "EventBus deliveries whose handler returned or threw.",
                consumers, Metrics::processed);
        counter(text, "approok_eventbus_message_errors_total", "EventBus deliveries that failed.", consumers, Metrics::errors);
        counter(text, "approok_eventbus_replies_total", "Terminal replies observed by the EventBus consumer.", consumers, Metrics::replies);
        counter(text, "approok_eventbus_processing_duration_seconds_total", "Cumulative EventBus handler duration in seconds.",
                consumers, metrics -> metrics.processingNanos() / 1_000_000_000.0);
        counter(text, "approok_eventbus_reply_duration_seconds_total", "Cumulative EventBus time to terminal reply in seconds.",
                consumers, metrics -> metrics.replyNanos() / 1_000_000_000.0);
    }

    private static String httpLabels(ListenerSample listener) {
        return label("listener_kind", listener.kind().name().toLowerCase(Locale.ROOT)) + ','
                + label("listener_id", listener.listenerId());
    }

    private static String label(String name, String value) {
        return name + "=\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + '"';
    }

    private static <T> void counter(StringBuilder text, String name, String help,
            List<Series<T>> series, Function<T, ? extends Number> read) {
        if (series.isEmpty()) return;
        text.append("# HELP ").append(name).append(' ').append(help).append('\n');
        text.append("# TYPE ").append(name).append(" counter\n");
        for (var sample : series) {
            text.append(name).append('{').append(sample.labels()).append("} ").append(read.apply(sample.value())).append('\n');
        }
    }

    /**
     * Associates the labels and value rendered for one Prometheus time series.
     */
    private record Series<T>(String labels, T value) {}
}
