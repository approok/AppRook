package com.approok.examples.eventbus;

import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Promise;
import com.approok.core.eventbus.EventBus;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.approok.examples.support.ExampleSupport;

import java.util.ArrayList;
import java.util.List;

/** Uses the local AppRook event bus to request a quote and publish one-way notifications. */
public final class EventBusExample {
    private static final String QUOTE = "quotes.calculate";
    private static final String AUDIT = "quotes.audit";
    private static final String METRICS = "quotes.metrics";
    private static final String INVALID_QUANTITY = "Quantity must be between 1 and 25";

    private EventBusExample() {
    }

    /**
     * Runs a successful and a rejected request, then sends the accepted quote to two local topics.
     *
     * @param args unused command-line arguments
     * @throws Exception if deployment, a request, or shutdown fails unexpectedly
     */
    public static void main(String[] args) throws Exception {
        var app = new EventBusApplication("example-event-bus", ExampleSupport.appRookConfig());
        try {
            ExampleSupport.deploy(app);
            runQuotes(app.eventBus());
        } finally {
            ExampleSupport.shutdown(app);
        }
    }

    private static void runQuotes(EventBus bus) throws Exception {
        List<String> notifications = new ArrayList<>();
        try {
            // The local bus invokes one handler per topic. Each notification has its own address.
            bus.consumer(QUOTE, EventBusExample::calculateQuote);
            bus.consumer(AUDIT, message -> notifications.add(
                    "Audit received quote for " + message.getBodyAsJsonObject().getInteger("quantity") + " units"));
            bus.consumer(METRICS, message -> notifications.add(
                    "Metrics received total of " + message.getBodyAsJsonObject().getInteger("totalCents") + " cents"));

            EventBusMessage accepted = requestQuote(bus, 2);
            if (!accepted.succeeded()) {
                throw new IllegalStateException("Expected a successful quote", accepted.cause());
            }
            JsonObject quote = accepted.getBodyAsJsonObject();
            if (quote.getInteger("quantity", 0) != 2 || quote.getInteger("totalCents", 0) != 1500) {
                throw new IllegalStateException("Unexpected quote: " + quote);
            }
            System.out.printf("Quote accepted for %d units totaling %d cents%n",
                    quote.getInteger("quantity"), quote.getInteger("totalCents"));

            EventBusMessage rejected = requestQuote(bus, 0);
            Throwable cause = rejected.cause();
            if (!rejected.failed() || cause == null || !INVALID_QUANTITY.equals(cause.getMessage())) {
                throw new IllegalStateException("Expected a validation failure", cause);
            }
            System.out.println("Quote rejected. " + cause.getMessage());

            // Local publish delivers inline. These consumers receive the payload without replying.
            bus.publish(AUDIT, quote);
            bus.publish(METRICS, quote);
        } finally {
            bus.removeConsumer(METRICS);
            bus.removeConsumer(AUDIT);
            bus.removeConsumer(QUOTE);
        }

        List<String> expected = List.of("Audit received quote for 2 units", "Metrics received total of 1500 cents");
        if (!notifications.equals(expected)) {
            throw new IllegalStateException("Unexpected published notifications: " + notifications);
        }
        notifications.forEach(System.out::println);
    }

    private static EventBusMessage requestQuote(EventBus bus, int quantity) throws Exception {
        var request = new EventBusMessage(new JsonObject().put("quantity", quantity)).setTopic(QUOTE);
        Promise<EventBusMessage> response = Promise.promise();
        bus.request(request, response::complete);
        // Wait at the command-line boundary and inspect the reply's own success or failure status.
        return ExampleSupport.await(response.future());
    }

    private static void calculateQuote(EventBusMessage request) {
        int quantity = request.getBodyAsJsonObject().getInteger("quantity", 0);
        if (quantity < 1 || quantity > 25) {
            request.replyFail(INVALID_QUANTITY);
            return;
        }
        request.replySuccess(new JsonObject().put("quantity", quantity).put("totalCents", quantity * 750));
    }
}
