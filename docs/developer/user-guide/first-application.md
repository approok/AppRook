# Run your first local application

Choose how you want to start. Both paths use JDK 25 and Maven. The bundled examples run from the AppRook 0.1.0 source tree. The standalone application resolves Core from a Maven repository containing the candidate.

- **[Run the bundled example](#build-and-run)** to see one JVM deploy an application, print its name and exit. Its `ExampleSupport` helper belongs to the examples project.
- **[Start your own Maven project](start-a-maven-project.md)** to build an application with your own POM and Java entry point, then [serve your first HTTP route](../how-to/serve-a-greeting.md).

Clone the repository that contains these guides or extract its source archive. Open a terminal in the resulting AppRook directory, where the root `pom.xml` is located. You can use an existing checkout that contains these guides. [Repository quickstart](../../../README.md#quickstart)

## Build and run

From the AppRook repository root, build the example and the modules it uses. Maven copies the runtime JARs into the example's `target/dependency` directory.

```sh
mvn -pl approok-examples -am -DskipTests package
```

Set the example classpath in your shell. In PowerShell on Windows, use a semicolon between entries.

```powershell
$exampleCp = 'approok-examples/target/classes;approok-examples/target/dependency/*'
```

In a POSIX shell on Linux or macOS, use a colon.

```sh
exampleCp='approok-examples/target/classes:approok-examples/target/dependency/*'
```

Run the same command in either shell.

```sh
java -cp "$exampleCp" com.approok.examples.helloworld.HelloWorld
```

Look for this line after the startup banner. The process then exits.

```text
Hello from AppRook! Application: hello-world
```

## What happened during deployment?

`EventBusApplication` is a Core application that can register message handlers. Constructing the object gives it a name and runtime settings. Deployment initializes local services, including the EventBus. The example waits for a successful deployment before reading the name. Its shutdown helper closes the context and worker event loops even if the lesson fails.

```java
var app = new EventBusApplication("hello-world", ExampleSupport.appRookConfig());
try {
    ExampleSupport.deploy(app);
    System.out.println("Hello from AppRook! Application: " + app.name());
} finally {
    ExampleSupport.shutdown(app);
}
```

The helper waits on the launcher thread. In your own application, register handlers after deployment succeeds. The next guide does this with a single AppRook dependency. [Start your own Maven project](start-a-maven-project.md)

Once you can deploy the runtime, use it to track stock. The first stock example stores quantities and finds items below five in the same process. The next one runs the query from a separate node. [Local stock](../../../approok-examples/README.md#query-and-update-a-local-cache) · [Distributed stock](../../../approok-examples/README.md#query-a-distributed-cache)

## Run the example

The entry point contains the complete application. Open the helper to see how the example selects the thread counts and waits for deployment. [HelloWorld.java](../../../approok-examples/src/main/java/com/approok/examples/helloworld/HelloWorld.java) · [ExampleSupport.java](../../../approok-examples/src/main/java/com/approok/examples/support/ExampleSupport.java) · [Run instructions](../../../approok-examples/README.md#deploy-a-local-application)
