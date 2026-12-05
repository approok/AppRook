# Configs

Change the number of worker threads and the greeting in the same file. AppRook reads the thread count when it builds the runtime. The example reads the greeting after deployment. Knowing which code reads a setting tells you where to put it and how to check that it took effect.

## Run your first configuration

From the repository root, build the examples with JDK 21 or 25 and Maven and set the classpath for your shell. Then run the bundled profile with the command below. The example starts a single JVM, prints the effective settings and exits. [PowerShell and POSIX setup](../user-guide/first-application.md#build-and-run)

```sh
java -cp "$exampleCp" com.approok.examples.configs.ConfiguredHelloApp -c --f approok-examples/src/main/resources/examples/configs/hello-demo.json
```

```text
Welcome to the AppRook demo, AppRook developer! (hello-demo, 1 context thread(s), 2 worker thread(s))
```

Open the file. `type` selects `EventBusApp`, `name` identifies the node and `eventBusConfig: {}` supplies the EventBus settings object. Under `appRookConfig` you can see the two pool sizes. Under `application` you can see `greeting` and `audience`. Copy the file, change `workerThreadCount` from `2` to `3`, then rerun the command with the copy's path. The final count should read `3 worker thread(s)`. [Demo file](../../../approok-examples/src/main/resources/examples/configs/hello-demo.json) · [Walk through a custom file](../how-to/configure-an-application.md)

## Find a setting

| What do you need to configure? | Where to start |
| --- | --- |
| Select a node role, supply a file, read environment variables or reuse a legacy profile | [Startup files and application types](startup.md) |
| Size the execution pools, control messaging timeouts, retain cache data or choose cache placement | [Runtime, EventBus and cache](runtime-and-cache.md) |
| Join a cluster, bind HTTP or HTTPS, route through a Gateway or expose OpenAPI | [Cluster, HTTP and Gateway](network.md) |
| Set up identities, OAuth, log outputs, the embedded MQTT broker, a client or a data provider | [Services, clients and providers](services.md) |
| Expose metrics or probes, export spans, or configure Management telemetry and history | [Observability and Management](operations.md) |

## Choose the configuration entry point

| Entry point | Who reads it and when | Example |
| --- | --- | --- |
| Startup JSON | `ApplicationInitializer` reads the top-level fields while building and deploying a node. | `endPointConfig.port` selects an HTTP listener port. [CRM API profile](../../../approok-examples/src/main/resources/examples/oauth/crm-api.json) |
| Application-owned JSON | The runtime passes `application` to the deployed application. Your code defines the names, defaults and validation of its own fields. Some AppRook applications also define fields here. | `application.audience` supplies a greeting. The RabbitMQ lesson reads `application.rabbitmq` to create a client. [Invoice profile](../../../approok-examples/src/main/resources/examples/rabbitmq/invoice.json) |
| Java options | Pass a configuration object to a constructor, builder or registration call. Its scope can be a runtime, one cache, one client or one operation. | `CacheConfig` describes the cache you register. [Local cache lesson](../../../approok-examples/src/main/java/com/approok/examples/cache/LocalCacheExample.java) |
| A lesson's own JSON | The launcher reads its chosen file layout and constructs the components it needs. Check the launcher before copying a file into a node profile. | `broker` and `client` feed two different MQTT parsers in one JVM. [Sensor lesson](../../../approok-examples/src/main/java/com/approok/examples/mqtt/MqttBrokerExample.java) |

## Run the example

Run the command above with `hello-demo.json` and then with your edited copy. The thread count comes from `app.getAppRookConfig()` and the greeting from `app.appConfig()`. [ConfiguredHelloApp.java](../../../approok-examples/src/main/java/com/approok/examples/configs/ConfiguredHelloApp.java) · [Demo JSON](../../../approok-examples/src/main/resources/examples/configs/hello-demo.json) · [Configuration lesson](../../../approok-examples/README.md#change-configuration-and-rerun)
