# Request a quote and handle a rejection

Use a local EventBus topic to calculate a price. A caller submits a quantity as JSON. The consumer returns a total in cents or rejects an out-of-range quantity. Run this lesson after building the examples with JDK 21 or 25 and Maven. [Build and classpath setup](../user-guide/first-application.md#build-and-run)

## 1. Register the calculation

After deployment, register a handler on `quotes.calculate`. The caller and consumer must use the same topic. This excerpt shows the consumer logic from the runnable lesson.

```java
bus.consumer("quotes.calculate", request -> {
    int quantity = request.getBodyAsJsonObject().getInteger("quantity", 0);
    if (quantity < 1 || quantity > 25) {
        request.replyFail("Quantity must be between 1 and 25");
        return;
    }
    request.replySuccess(new JsonObject()
            .put("quantity", quantity)
            .put("totalCents", quantity * 750));
});
```

The early return ends the invalid-quantity path. Each request receives one terminal reply.

## 2. Read the reply

Send the request on the deployed application's bus. Inspect the reply's outcome before reading its body. A rejected quote carries the failure in `cause()`.

```java
var request = new EventBusMessage(new JsonObject().put("quantity", 2))
        .setTopic("quotes.calculate");
bus.request(request, reply -> {
    if (reply.failed()) {
        System.out.println("Quote rejected. " + reply.cause().getMessage());
        return;
    }
    var quote = reply.getBodyAsJsonObject();
    System.out.printf("Quote accepted for %d units totaling %d cents%n",
            quote.getInteger("quantity"), quote.getInteger("totalCents"));
});
```

A local reply can invoke the callback before `request` returns. Keep it short. The complete lesson uses a promise to inspect the result on the launcher thread, then publishes the accepted quote to separate audit and metrics topics. It removes the registrations when the lesson finishes. [API and callback behavior](../api/eventbus-request-reply.md)

## 3. Check both outcomes

Run the complete lesson from the repository root with the classpath from the setup step.

```sh
java -cp "$exampleCp" com.approok.examples.eventbus.EventBusExample
```

The launcher requests two units, then submits zero. Look for these two lines before the one-way notifications.

```text
Quote accepted for 2 units totaling 1500 cents
Quote rejected. Quantity must be between 1 and 25
```

## Run the example

Use `requestQuote` and `calculateQuote` to follow the request in the complete class. `runQuotes` verifies both outcomes and the notification deliveries. [EventBusExample.java](../../../approok-examples/src/main/java/com/approok/examples/eventbus/EventBusExample.java) · [Run instructions](../../../approok-examples/README.md#request-and-publish-on-the-eventbus)
