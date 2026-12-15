# Startup files and application types

## Try the packaged HTTP Quickstart

With the `com.approok:approok-app` artifact and its runtime dependencies in `target/dependency`, run this command with Java 21 from the directory containing `target`.

```sh
java -cp "target/dependency/*" com.approok.app.Quickstart
```

Quickstart runs in one JVM and binds HTTP to `127.0.0.1` on a port chosen by the operating system. Open the URL it prints after startup. A GET to `/` returns HTTP 200 and `AppRook is running`. Press Ctrl+C to stop the listener and release the port.

Quickstart needs no startup file. Continue using the existing [HelloWorld example](../../../approok-examples/src/main/java/com/approok/examples/helloworld/HelloWorld.java) for an embedded EventBus that prints a greeting and exits without opening a listener.

## Start a configured local node

Start with a local EventBus node. Save this complete file as `hello-local.json` and run it with the greeting launcher from [Configs](README.md#run-your-first-configuration).

```json
{
  "type": "EventBusApp",
  "name": "hello-local",
  "eventBusConfig": {},
  "appRookConfig": { "contextThreadCount": 1, "workerThreadCount": 2 },
  "application": { "greeting": "Hello", "audience": "config reader" }
}
```

```sh
java -cp "$exampleCp" com.approok.examples.configs.ConfiguredHelloApp -c --f hello-local.json
```

Look for `Hello, config reader! (hello-local, 1 context thread(s), 2 worker thread(s))`. Each process reads its file at startup. Rerun it after changing a value.

## Select the role

Supply a nonempty `name` and a `type`. The initializer compares role names without regard to case. Supply an `eventBusConfig` object, even if it is empty, for every role except `MqttBrokerApp`, which also accepts omission. An HTTP role requires an `endPointConfig` whose `rootPath` starts with `/`. Setting `ssl` to `true` requires `sslConfiguration`. [Role lookup](../../../approok-core/src/main/java/com/approok/core/type/NodeType.java) · [Initializer build branches](../../../approok-app/src/main/java/com/approok/app/ApplicationInitializer.java)

| `type` | What it starts | Additional settings |
| --- | --- | --- |
| `EventBusApp` | A message-handling application | Add `clusterConfig` to join a cluster. Use `application` for your own payload. |
| `RestAPIApp` | An HTTP service | Supply `endPointConfig`. Including `application.oauthConnections` or `application.oidcLogin` selects the OAuth connections application. [Login profile](../../../approok-examples/src/main/resources/examples/oauth/crm-google-oidc.json) |
| `GatewayApp` | An HTTP entry point for services | Supply `endPointConfig`. Tune routing and API publication under the optional `gatewayConfig`. [Gateway settings](network.md#gateway) |
| `AuthApp` | The authentication service | Supply `endPointConfig` and `authOptions`. Add `cipherOptions` when using the cipher configuration. [Identity settings](services.md#identity-and-oauth) |
| `OAuthAuthorizationServerApp` | An OAuth authorization server | Supply `endPointConfig` and the issuer configuration in `oauthAuthorizationServer`. [Issuer profile](../../../approok-examples/src/main/resources/examples/oauth/crm-auth.json) |
| `LoggingApp` | The Log Service | Supply `endPointConfig` and `loggerConfig`. A service user repository, when supplied, has a `users` array. [Log Service settings](services.md#logging) |
| `ManagementApp` | The Management service | Supply a TLS endpoint. `managementConfig` overrides Management defaults, including the user file. [Management settings](operations.md#management) |
| `MqttBrokerApp` | An embedded MQTT broker | `mqttBrokerConfig` supplies listeners, protocol, store and limits. Omit it to use broker defaults. [Broker settings](services.md#mqtt-and-rabbitmq) |

`WorkerApp` appears in the node-type enum. The initializer has no build branch for that role. To run a queue worker, register it in an application as in the [invoice worker lesson](../../../approok-examples/README.md#submit-jobs-to-a-queue-worker).

## Resolve a file and its values

1. **Select the input.** An initializer-based launcher accepts `-c --f <path>`. Give it a JSON object. The initializer's direct file reader inspects the first character, so start the file with `{` and save it as UTF-8 without a BOM. A Java launcher can instead load a `JsonObject` and pass it to `ApplicationInitializer.setConfig`. The greeting launcher's `--profile demo` switch selects a bundled resource in that example.
2. **Include application data.** Within `application`, `"rules": "@FILE(rules.json)"` loads a JSON object or array as the value of `rules`. Begin the included file with `{` or `[`. Relative paths resolve from the JVM working directory. A missing file fails the read.
3. **Resolve environment values.** Use a complete value such as `"audience": "$ENV(APPROOK_EXAMPLE_AUDIENCE)"`. The initializer walks maps and replaces string values and string list entries. A missing variable becomes `null` for ordinary fields. Replacement produces a string for a present variable. Use JSON numbers and booleans for typed fields. Objects inside arbitrary arrays do not get the generic recursive map pass. The initializer separately processes MQTT broker listener objects and validates the runtime security profile.
4. **Select the runtime block.** Use an `appRookConfig` object for new configurations. Ordinary runtime settings come from the first present key in this order: `appRookConfig`, `AppRookConfig`, `wiLabsConfig`, `WiLabsConfig`. If all are omitted, the initializer uses `AppRookConfig.defaultConfig()`. Every explicit security profile under these aliases participates in profile validation. [Loading and expansion](../../../approok-app/src/main/java/com/approok/app/ApplicationInitializer.java) · [Runtime defaults](../../../approok-core/src/main/java/com/approok/core/app/AppRookConfig.java)

## Select a security profile

AppRook selects **Production** when Java, JSON and the process environment supply no explicit choice. Select **Development** explicitly for local development. Select **Legacy** explicitly for a migration that requires it. Older JSON section names and Java configuration classes follow the same selection rules. Continue configuring TLS, listeners and peer authentication for each service. Any supported migration exception requires its own explicit setting.

Set `securityProfile` in the runtime block. In the complete `hello-local.json` file above, replace the runtime block with this one for local development.

```json
"appRookConfig": {
  "contextThreadCount": 1,
  "workerThreadCount": 2,
  "securityProfile": "Development"
}
```

JSON and the process variable `APPROOK_SECURITY_PROFILE` accept `Production`, `Development` and `Legacy` without regard to case. JSON also accepts a complete reference such as `"$ENV(APP_PROFILE)"`. The named variable must be present and contain a valid profile. AppRook rejects null, empty values, unknown names, wrong JSON types, unresolved or malformed references and any disagreement among explicit selections. A rejection names the setting or source and occurs before deployment opens listeners or joins a cluster.

In an existing runtime section written as a list of settings objects, every `securityProfile` declaration must be valid and agree with the others. Ordinary settings in that list use the last value for each key.

In Java, pass the settings to the application constructor or to `ApplicationBuilder.setAppRookConfig`.

```java
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.SecurityProfile;

var settings = AppRookConfig.defaultConfig();
settings.setSecurityProfile(SecurityProfile.DEVELOPMENT);
```

Use `AppRookConfig.getSecurityProfile()` to resolve the settings for the next application startup. A running application uses the profile validated for its deployment. When creating settings with `AppRookConfig.of(JsonObject)`, any additional Java selection must agree with the JSON setting. Apply a Java selection again after reading a Java serialized configuration. To change the active profile, update the startup settings and restart the application.

## Migrate or roll back profile selection

1. Inventory existing public listeners, discovery peers and configured TLS. Save the working configuration and environment alongside the exact binary used to deploy them.
2. Keep one explicit profile source or make all sources agree. Check older runtime aliases for copied declarations. Populate a referenced variable with a supported name or remove the entire declaration to use the default.
3. Start the new version with the chosen profile in a test environment. Confirm that expected endpoints and peers work with the configured security settings. If startup rejects the profile, correct the source named by the error and restart.
4. To roll back, restore the verified previous binary, configuration and environment as a unit. Restore the previous listener access controls and TLS settings before resuming traffic. Remove new profile declarations when reinstating the previous configuration.

## Diagnose a profile

| Observation | What to check |
| --- | --- |
| The greeting changes but thread counts stay the same | Put `greeting` under `application` and counts under the selected runtime block. Check for an earlier alias. |
| An HTTP profile fails before it binds | Check `rootPath`, the TLS flag, the keystore path and required sections for the role. |
| An included file works in the IDE only | Compare the launch working directories. Both the CLI profile path and relative `@FILE(...)` paths depend on that directory. |
| A telemetry profile fails during decoding | Supply integer `schemaVersion: 1`. Define `telemetryConfig` once, either at the root or inside the selected runtime block. [Telemetry settings](operations.md#telemetry-schema-version-1) |

## Run the example

Set the audience in the shell where you configured the classpath.

PowerShell

```powershell
$env:APPROOK_EXAMPLE_AUDIENCE = 'team'
```

POSIX shell

```sh
export APPROOK_EXAMPLE_AUDIENCE='team'
```

Run the development profile in that shell.

```sh
java -cp "$exampleCp" com.approok.examples.configs.ConfiguredHelloApp
```

The greeting begins with `Hello, team!`. Compare it with the greeting from the explicit file at the top of this page. [ConfiguredHelloApp.java](../../../approok-examples/src/main/java/com/approok/examples/configs/ConfiguredHelloApp.java) · [Development JSON](../../../approok-examples/src/main/resources/examples/configs/hello-dev.json) · [Configuration lesson](../../../approok-examples/README.md#change-configuration-and-rerun)
