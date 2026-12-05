# Change a greeting and the worker count with JSON

Use one Java launcher with two startup profiles. `appRookConfig` configures the runtime. The `application` object contains values that your code reads after deployment. Build the examples with JDK 21 or 25 and Maven, then run these commands from the repository root in the shell where you set the classpath. [Build and classpath setup](../user-guide/first-application.md#build-and-run)

## Run the bundled profile

```sh
java -cp "$exampleCp" com.approok.examples.configs.ConfiguredHelloApp --profile demo
```

The demo profile sets one context thread and two worker threads. Its greeting confirms which profile the launcher loaded.

```text
Welcome to the AppRook demo, AppRook developer! (hello-demo, 1 context thread(s), 2 worker thread(s))
```

## Supply your own file

Save the following as `hello-team.json` in the repository root. The initializer uses `type` to build a local EventBus application. The launcher reads `greeting` and `audience` from `app.appConfig()`.

```json
{
  "type": "EventBusApp",
  "name": "hello-team",
  "appRookConfig": { "contextThreadCount": 1, "workerThreadCount": 1 },
  "eventBusConfig": {},
  "application": { "greeting": "Hello", "audience": "team" }
}
```

Pass the file to the same launcher. It prints the new name, greeting and thread counts, then exits.

```sh
java -cp "$exampleCp" com.approok.examples.configs.ConfiguredHelloApp -c --f hello-team.json
```

```text
Hello, team! (hello-team, 1 context thread(s), 1 worker thread(s))
```

For other node roles or configuration keys, use the [startup reference](../configs/startup.md) and the [Configs index](../configs/README.md).

## Run the example

The launcher accepts either a bundled profile or a path. The development profile also shows how to read the audience from an environment variable. [ConfiguredHelloApp.java](../../../approok-examples/src/main/java/com/approok/examples/configs/ConfiguredHelloApp.java) · [Demo JSON](../../../approok-examples/src/main/resources/examples/configs/hello-demo.json) · [Development JSON](../../../approok-examples/src/main/resources/examples/configs/hello-dev.json) · [Run instructions](../../../approok-examples/README.md#change-configuration-and-rerun)
