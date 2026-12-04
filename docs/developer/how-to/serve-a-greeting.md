# Serve your first HTTP route

Serve a JSON greeting on your computer. You'll start the service in one terminal, ask it to greet you from another, and see how the same handler responds when you leave out your name.

## Add Web to your Maven project

Start with the [standalone Maven project](../user-guide/start-a-maven-project.md). If Web 0.1.0 is already available in your local Maven repository, proceed to the dependency change below. Otherwise, from the **AppRook source checkout** you used for that project, install the Web module and its dependencies.

```sh
mvn -pl approok-web -am -DskipTests install
```

Return to **your `hello-app` directory**. In `pom.xml`, change the AppRook dependency's artifact ID from `approok-core` to `approok-web`. Keep the version at `0.1.0`. Web brings in Core, so your original `HelloApp` still compiles.

## Write the handler

Save the following as `src/main/java/GreetingServer.java` alongside `HelloApp.java`. The router calls your handler for `GET /greetings`. The handler reads the query parameter and ends the response on both paths.

```java
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.json.JsonObject;
import com.approok.web.HttpUtil;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpServerConfig;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

public final class GreetingServer extends RestAPIApplication {
    private GreetingServer(AppRookConfig config) {
        super("greetings", config);
    }

    @Override
    protected void configureRoutes() throws IOException {
        super.configureRoutes();
        getRouter().route(HttpMethod.GET, "/greetings").handler(ctx -> {
            String name = ctx.request().getParam("name");
            if (name == null || name.isBlank()) {
                HttpUtil.endResponse(ctx.response(), HttpResponseStatus.BAD_REQUEST,
                        new JsonObject().put("error", "A name is required"));
                return;
            }
            HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK,
                    new JsonObject().put("message", "Hello, " + name + "!"));
        });
    }

    public static void main(String[] args) throws Exception {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var app = new GreetingServer(config);
        app.setClusterConfig(new ClusterConfig("local"));
        app.setClustered(false);
        var endpoint = HttpServerConfig.of("127.0.0.1", 8181, "/");
        app.setEndPointConfig(endpoint);

        try {
            var ready = new CompletableFuture<AsyncResult<GreetingServer>>();
            app.deploy(ready::complete);
            awaitSuccess(ready);
            System.out.printf("Listening on http://%s:%d/greetings%n", endpoint.getHost(), endpoint.getPort());
            System.out.println("Press Enter to stop.");
            System.in.read();
        } finally {
            try {
                var stopped = new CompletableFuture<AsyncResult<Void>>();
                app.stopApplication(stopped::complete);
                awaitSuccess(stopped);
            } finally {
                var contexts = app.getContextEventLoopGroup().shutdownGracefully(0, 10, TimeUnit.SECONDS);
                var workers = app.getWorkerEventLoopGroup().shutdownGracefully(0, 10, TimeUnit.SECONDS);
                contexts.get(10, TimeUnit.SECONDS);
                workers.get(10, TimeUnit.SECONDS);
            }
        }
    }

    private static void awaitSuccess(CompletableFuture<? extends AsyncResult<?>> operation) throws Exception {
        var result = operation.get(10, TimeUnit.SECONDS);
        if (result.failed()) {
            throw new IllegalStateException(result.cause());
        }
    }
}
```

## Start the service in terminal one

From `hello-app`, run these commands in PowerShell or a POSIX shell. The clean build puts your application JAR and the Web dependencies together in `target`.

```sh
mvn clean package dependency:copy-dependencies "-DincludeScope=runtime" "-DoutputDirectory=target"
java -cp "target/*" GreetingServer
```

Wait for the following lines and leave the terminal open. The launcher prints them after the listener has bound to the loopback address. If port 8181 is in use, change the port in the Java file and the URLs below, then rebuild.

```text
Listening on http://127.0.0.1:8181/greetings
Press Enter to stop.
```

## Send two requests from terminal two

Run these commands in PowerShell on Windows.

```powershell
curl.exe -i "http://127.0.0.1:8181/greetings?name=Ada"
curl.exe -i "http://127.0.0.1:8181/greetings"
```

In a POSIX shell on Linux or macOS, run these commands.

```sh
curl -i "http://127.0.0.1:8181/greetings?name=Ada"
curl -i "http://127.0.0.1:8181/greetings"
```

| Request | Status | JSON body |
| --- | --- | --- |
| With `name=Ada` | `200 OK` | `{"message":"Hello, Ada!"}` |
| Without `name` | `400 Bad Request` | `{"error":"A name is required"}` |

Replace `Ada` with your name and send the first request again. To change the route itself, press Enter in terminal one, edit the greeting in `configureRoutes`, then repeat the build and run steps. If your handler needs to read a file or call a blocking driver, [move the lookup to a worker](../user-guide/contexts-and-workers.md#from-a-request-to-a-worker-and-back).

## Run the example

The bundled REST lesson extends this handler with a POST route and HTTPS. Its launcher sends its own requests, checks their responses and closes the listener. [HTTP and HTTPS lesson](../../../approok-examples/README.md#compare-http-and-https) · [RestExampleLauncher.java](../../../approok-examples/src/main/java/com/approok/examples/web/RestExampleLauncher.java)
