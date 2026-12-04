# Start your own Maven project

Build an application that sends a local EventBus request and prints its reply. You own the POM, the launcher and the greeting. The only AppRook dependency is `approok-core`.

## Prepare Core for the local preview

The preview uses `com.approok:approok-core:0.1.0`. Maven Central availability is pending. If your Maven repository already contains the rehearsed package, proceed to the application. Otherwise use the 0.1.0 candidate checkout.

Use JDK 25 and Maven. From the root of the [AppRook source checkout](first-application.md), run the following command. It installs the 0.1.0 Core artifact in your local Maven repository so a separate project can resolve it.

```sh
mvn -pl approok-core -am -DskipTests install
```

## Create the application

Create a directory named `hello-app` alongside the AppRook checkout. Put these two files inside it.

```text
hello-app/
  pom.xml
  src/main/java/HelloApp.java
```

Save this as `pom.xml`.

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>example</groupId>
  <artifactId>hello-app</artifactId>
  <version>1.0.0</version>
  <properties>
    <maven.compiler.release>25</maven.compiler.release>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
  <dependencies>
    <dependency>
      <groupId>com.approok</groupId>
      <artifactId>approok-core</artifactId>
      <version>0.1.0</version>
    </dependency>
  </dependencies>
  <build>
    <plugins>
      <plugin>
        <groupId>org.apache.maven.plugins</groupId>
        <artifactId>maven-compiler-plugin</artifactId>
        <version>3.15.0</version>
      </plugin>
    </plugins>
  </build>
</project>
```

Save the following as `src/main/java/HelloApp.java`. Once deployment succeeds, the consumer listens on `greet`. The launcher sends it an empty JSON object and prints the `text` field from the reply.

```java
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.json.JsonObject;

public final class HelloApp {
    public static void main(String[] args) throws Exception {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var app = new EventBusApplication("hello", config);
        app.setClusterConfig(new ClusterConfig("local"));
        app.setClustered(false);

        try {
            var ready = new CompletableFuture<AsyncResult<EventBusApplication>>();
            app.deploy(ready::complete);
            awaitSuccess(ready);

            var bus = app.eventBus();
            bus.consumer("greet", request -> request.replySuccess(
                    new JsonObject().put("text", "Hello from AppRook!")));
            var greeting = new CompletableFuture<String>();
            bus.request("greet", new JsonObject(), reply -> {
                if (reply.succeeded()) {
                    greeting.complete(reply.getBodyAsJsonObject().getString("text"));
                } else {
                    greeting.completeExceptionally(reply.cause());
                }
            });
            System.out.println(greeting.get(10, TimeUnit.SECONDS));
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

## Run it and change the reply

From `hello-app`, package the application and copy its runtime JARs next to `hello-app-1.0.0.jar` in `target`. The same two commands work in PowerShell and POSIX shells.

```sh
mvn package dependency:copy-dependencies "-DincludeScope=runtime" "-DoutputDirectory=target"
java -cp "target/*" HelloApp
```

After the startup banner, look for this line. The process then exits.

```text
Hello from AppRook!
```

Change the text in `replySuccess` to `Hello from my app!`, repeat the Maven and Java commands, and look for your new greeting. The launcher waits for the reply on its main thread. The event loop stays free to deliver it. On exit, the launcher waits for `stopApplication` to finish stopping runtime services before shutting down the context and worker groups.

## Serve the greeting over HTTP

Keep this project for the next lesson. Add Web, start a listener and send a request from a second terminal. [Serve your first HTTP route](../how-to/serve-a-greeting.md)

The examples project uses the same request-and-reply pattern for a price calculation. [Runnable EventBus lesson](../../../approok-examples/README.md#request-and-publish-on-the-eventbus) · [EventBusExample.java](../../../approok-examples/src/main/java/com/approok/examples/eventbus/EventBusExample.java)
