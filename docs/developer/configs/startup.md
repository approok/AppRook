# Startup files and application types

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
3. **Resolve environment values.** Use a complete value such as `"audience": "$ENV(APPROOK_EXAMPLE_AUDIENCE)"`. The initializer walks maps and replaces string values and string list entries. A missing variable becomes `null`. Replacement produces a string for a present variable. Use JSON numbers and booleans for typed fields. Objects inside arbitrary arrays do not get the generic recursive map pass. The initializer separately processes MQTT broker listener objects.
4. **Select the runtime block.** The initializer checks these keys in order and uses the first one present. `appRookConfig`, `AppRookConfig`, `wiLabsConfig`, `WiLabsConfig`. The selected object supplies the whole block. Write new profiles with one `appRookConfig`. Omitting all four selects `AppRookConfig.defaultConfig()`. [Loading and expansion](../../../approok-app/src/main/java/com/approok/app/ApplicationInitializer.java) · [Runtime defaults](../../../approok-core/src/main/java/com/approok/core/app/AppRookConfig.java)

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
