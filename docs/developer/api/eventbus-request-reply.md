# EventBus request/reply

Use these Java methods to register a consumer, send a request to one consumer and report a terminal result. They belong to `com.approok:approok-core:0.1.0`. Obtain the initialized bus from the deployed application's `eventBus()`. The topic and message types are in `com.approok.core.eventbus`. [EventBus source and Javadoc](../../../approok-core/src/main/java/com/approok/core/eventbus/EventBus.java) · [EventBusMessage source and Javadoc](../../../approok-core/src/main/java/com/approok/core/eventbus/EventBusMessage.java)

## Registration and cleanup

| Signature | Contract |
| --- | --- |
| `Consumer consumer(String topic, Handler<EventBusMessage> handler)` | Registers a handler on this node and returns its registration. Clustered registration initiates an announcement. Its return establishes local registration and can precede remote discovery. |
| `void removeConsumerRegistration(Consumer registration)` | Releases the registration returned by `consumer`. Use this when multiple components register against the same topic. |
| `void removeConsumer(String topic)` | Removes local registrations for that topic. The quote lesson owns its local topics and uses this form at shutdown. |

## Request and callback

```java
void request(EventBusMessage eventBusMessage, Handler<EventBusMessage> responseHandler)
```

Set the destination with `setTopic` before calling. The overload sets the source node ID, prefers a matching local consumer and enables waiting for an unavailable consumer in clustered operation. On local delivery the handler and reply callback can both run inline. Register after successful deployment and prepare callback state before sending. [Request implementation](../../../approok-core/src/main/java/com/approok/core/eventbus/EventBus.java)

```java
void request(EventBusMessage eventBusMessage, boolean enableQueue,
             boolean preferLocalConsumer, Handler<EventBusMessage> replyHandler)
```

This overload exposes selection and queue policy. With `enableQueue=false`, an unsuccessful target search reports a failed message through the callback. Starting with 0.2.0, the configured response timeout applies to local and remote requests. Inspect `succeeded()` or `failed()` on the **reply message**. A promise completed with that message can itself complete successfully while carrying a rejected quote. Read `getBodyAsJsonObject()` on the successful path and `cause()` on failure.

| EventBus setting | Default | Applies to |
| --- | ---: | --- |
| `timeout` | 60,000 ms | Response timeout, also used when registering a queued request. AppRook 0.1.0 applies the response timeout only to remote requests. |
| `exploreTimeout` | 10,000 ms | Consumer discovery. |
| `requestQueueSize` | 100 | Configured capacity of a waiting-request queue for a topic. |
| `queueSizeMode` | `ACCEPT_NEW` | Starting with 1.0.0, each topic queue uses this setting when created. |

These defaults belong to `EventBusConfig`. The local example's bounded wait is a separate launcher decision. [Configuration declarations](../../../approok-core/src/main/java/com/approok/core/eventbus/EventBusConfig.java)

## Request failures in 1.0.0

Without a cluster, a request with no local consumer fails immediately. If a remote consumer throws a runtime exception before its first reply, the caller receives a generic failure. The exception details stay on the remote node.

In a cluster, a request can wait for a consumer. When the topic queue fills, every rejected or evicted request receives a failed reply with `QUEUE_FULL` as the cause message. For example, if A and B fill a queue of two and C arrives next, the configured mode determines which requests remain.

| Mode | Remain in order | Fail immediately |
| --- | --- | --- |
| `ACCEPT_NEW` (default) | B, C | A |
| `HOLD_EXISTING` | A, B | C |
| `CLEAR_ALL` | C | A, B |

When upgrading, check handlers that previously waited for a timeout on overflow. The response deadline covers time spent waiting in the queue and looking up a target for a queued request. An expired request is skipped before dispatch. A timeout after dispatch does not cancel work already in progress.

## Terminal replies

| Signature | Contract |
| --- | --- |
| `ChannelFuture replySuccess(JsonObject response)` | Encodes the JSON payload and sends a successful terminal reply. |
| `ChannelFuture replyFail(String message)` | Sends a failed terminal reply with a cause carrying this message. |

A local reply invokes the attached reply callback inline and returns `null`. A remote reply returns the Netty write future. Calling `reply` on an already terminated message throws `InteracMessageException`. The caller observes the business result in its response handler. [Reply implementation](../../../approok-core/src/main/java/com/approok/core/eventbus/EventBusMessage.java)

## Run the example

The quote lesson sends a valid and an invalid quantity and reads the reply in both cases. [EventBusExample.java](../../../approok-examples/src/main/java/com/approok/examples/eventbus/EventBusExample.java) · [Run instructions and expected output](../how-to/request-a-quote.md#3-check-both-outcomes)
