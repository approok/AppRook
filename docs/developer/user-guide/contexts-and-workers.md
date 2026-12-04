# Choose where a handler does its work

A greeting handler can read a query parameter and build a small JSON response immediately. Suppose the greeting now needs a customer's preferred name from a blocking database driver. While the driver waits, other callbacks assigned to the same event loop would have to wait too. Move that lookup to a worker and let the handler return.

## From a request to a worker and back

1. In the HTTP handler, read and validate the input. Copy the customer ID into a local value and capture the request's channel executor with `ctx.request().getSocket().executor()`.
2. Call `app.runOnWorker(...)` to perform the blocking lookup on the application's worker group. Capture the value or the failure there. A worker also has a finite number of threads, so give the lookup a timeout appropriate to the driver.
3. Schedule a short callback on the captured channel executor to finish this HTTP response. Send a response on the failure path too. The handler can return as soon as it has submitted the work.

Try it with a blocking file read. In [your greeting server](../how-to/serve-a-greeting.md#write-the-handler), keep the missing-name check. Replace the final successful `HttpUtil.endResponse(...)` call with this code. The handler captures the response and its executor before handing off the work.

```java
var response = ctx.response();
var channelExecutor = ctx.request().getSocket().executor();
runOnWorker(ignored -> {
    try {
        String prefix = java.nio.file.Files.readString(java.nio.file.Path.of("greeting.txt")).strip();
        channelExecutor.execute(() -> HttpUtil.endResponse(response, HttpResponseStatus.OK,
                new JsonObject().put("message", prefix + ", " + name + "!")));
    } catch (IOException failure) {
        channelExecutor.execute(() -> HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR,
                new JsonObject().put("error", "Greeting file unavailable")));
    }
});
```

Save `Welcome` in `hello-app/greeting.txt`. From `hello-app`, rebuild the server and repeat the request with `name=Ada`. You'll see `{"message":"Welcome, Ada!"}`. Rename the file and repeat the request while the server is running. The handler sends `500 Internal Server Error` because the worker could not read the file.

For application callbacks, the destination can be the AppRook context group instead. `app.runOnContext(...)` submits work to that group. An HTTP channel has its own event loop, and a context group with several threads may schedule successive callbacks on different threads. Choose the executor that owns the state you need to touch. [Context and worker dispatch](../../../approok-core/src/main/java/com/approok/core/Context.java) · [HTTP request dispatch](../../../approok-web/src/main/java/com/approok/web/http/HttpServerChannelInitializer.java) · [HTTP request socket](../../../approok-web/src/main/java/com/approok/web/http/HttpRequest.java)

## See the handoff

The EventLoop example makes the handoff visible without a database. Its launcher schedules a calculation on a worker. The worker captures its thread name and sends the answer back to the application context.

```java
app.runOnWorker(ignored -> {
    String worker = Thread.currentThread().getName();
    int total = 20 + 22;
    app.runOnContext(context -> work.complete(total + " on " + worker
            + ", delivered on " + Thread.currentThread().getName()));
});
```

Here `work` is a `CompletableFuture<String>` observed on the launcher thread. Blocking on that future inside the context callback could hold up the very callback that completes it. The same lesson schedules two timers and cancels one. Their callbacks also need to return promptly.

## Run the example

From the AppRook source root, [build the examples and set the classpath](first-application.md#build-and-run), then run the lesson.

```sh
java -cp "$exampleCp" com.approok.examples.eventloop.EventLoopExample
```

Find the line beginning with `Worker result: 42`. The name before `delivered on` belongs to the worker, and the name after it belongs to the context thread. The final line confirms that the canceled timer stayed silent. [EventLoopExample.java](../../../approok-examples/src/main/java/com/approok/examples/eventloop/EventLoopExample.java) · [Example catalog](../../../approok-examples/README.md#schedule-context-work-and-timers)
