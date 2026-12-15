# Observability and Management

To check whether a service can take traffic, enable a readiness probe on that service. To keep a history of node activity, configure telemetry on the producing nodes and retention on Management. These settings have different consumers and can be used together.

## Expose a signal from one application

Place these sections at the root of a startup file and include `approok-observability` and its dependencies on the runtime classpath. Each output is opt-in. Use the JSON boolean `true` to enable it. A startup warning can report that a provider failed to start while the application itself deployed. Check the actual signal at its destination. [Provider startup](../../../approok-app/src/main/java/com/approok/app/ApplicationInitializer.java)

| Section | Fields and defaults | How to check it |
| --- | --- | --- |
| `metricsConfig` | `enabled`, `host` (default `127.0.0.1`), `port` (`9464`), `eventBusTopics` (array of selected topics). | Scrape `GET /metrics` on the metrics listener. [Prometheus JSON](../../../approok-examples/src/main/resources/examples/observability/prometheus.json) |
| `healthConfig` | `enabled`, `host` (`127.0.0.1`), `port` (`9465`), `timeoutMs` (`250`), `requiredEventBusTopics` (optional array of exact local topics). | `GET /livez` checks event loop responsiveness. `GET /readyz` also checks deployment, application HTTP availability when applicable, and required topic registrations. Expect HTTP 200 when up or 503 when down. Each admitted probe gets its own `timeoutMs` wait for the application context. Up to 17 probes can wait concurrently and share a pending context check. Application readiness callbacks run one at a time. The listener closes excess connections when it reaches capacity. [Health JSON](../../../approok-examples/src/main/resources/examples/observability/health-invoice.json) |
| `tracingConfig` | `enabled`, `endpoint` (default `http://127.0.0.1:4318/v1/traces`), `serviceName` (runtime name), `sampleRatio` (`0.0` to `1.0`, default `1.0`). | Generate a request and look for spans at the configured OTLP trace collector. The invoice lesson follows it through the Gateway and EventBus. [Trace lesson](../../../approok-examples/README.md#trace-an-invoice-from-the-gateway-to-its-eventbus-log) |

After successful application deployment, the startup launcher prepares the configured OTLP exporter on a worker and attaches it before the `deployed` callback. If shutdown starts while deployment is pending, the launcher cancels the pending notification and releases any late tracing resources. Requests made after startup can produce spans for the collector. Java integrations can read the profile selected for an application through `SecurityProfile.forDeployment(application)`.

For log export, the Log Service reads `loggerConfig.otlp` and uses a logs endpoint. [Configure logging](services.md#logging) · [Metrics, probes and tracing implementations](../../../approok-observability/src/main/java/com/approok/observability)

## Telemetry schema version 1

Add one `telemetryConfig` object at the root or inside the selected `appRookConfig`. The parser requires the integer `schemaVersion: 1` and rejects unknown fields in its versioned sections. For example, if a producer generates more events than you want to retain, choose producer limits on the sending node and event retention limits on Management. Here is a fragment to add to a complete node profile.

```json
{
  "telemetryConfig": {
    "schemaVersion": 1,
    "producer": { "enabledTypes": ["HTTP", "EVENTBUS"], "flushIntervalMs": 1000 },
    "events": { "retentionMs": 86400000, "maxRecords": 10000 }
  }
}
```

The JSON files linked below are telemetry fragments. Copy the desired section into the startup profile for the node that consumes it.

| Section | Where it applies and what you can change | Example or field contract |
| --- | --- | --- |
| `producer` | On the sender, set `flushIntervalMs`, `flushBatchSize`, `maxPoolSize`, `maxBatchBytes`, `maxPendingBytes` and `collectorAddress`. `enabledTypes` selects from `CLUSTER`, `EVENTBUS`, `TCP`, `HTTP`, `CACHE`, `QUEUE_WORKER` and `AUTH`. Versioned producer options override supplied legacy `wiTelemetryConfig` values field by field. | [Producer example](../../../approok-examples/src/main/resources/examples/configs/telemetry-v1.json) · [Domain enum](../../../approok-core/src/main/java/com/approok/core/telemetry/WiTelemetryType.java) |
| `events` | Management's event cache. `retentionMs` bounds age, `maxRecords` bounds count, `maxBytes` bounds bytes. Each supplied age or count overrides its corresponding legacy Management setting. | [Retention resolution](../../../approok-management/src/main/java/com/approok/management/TelemetryRetention.java) |
| `liveTraffic` | Select the traffic window and buckets (defaults `300` and `5` seconds), maximum addresses (`16384`), maximum edges (`4096`) and optional country file. | [Traffic example](../../../approok-examples/src/main/resources/examples/configs/telemetry-v1.json) |
| `trends` | Enable stored trends, select a directory and disk budget, and choose polling, allowed lateness and query limits. Tier entries define resolution and retention in seconds and a maximum byte budget. | [Trend tiers](../../../approok-examples/src/main/resources/examples/configs/telemetry-trends-v1.json) |
| `nodeResources` | Enable JVM and environment observations independently. `sampleIntervalMs` defaults to `5000`. | [Node sampling](../../../approok-examples/src/main/resources/examples/configs/telemetry-node-resources-v1.json) |
| `gatewayUniqueIp` | Choose daily or monthly Gateway counts, time zone, precision and retention. Set the key file, Gateway identity, polling and storage budgets for the configured roles. | [Gateway counting](../../../approok-examples/src/main/resources/examples/configs/telemetry-gateway-unique-ip-v1.json) |
| `health` | Set `pollIntervalMs`, `staleAfterMs` and `maxNodes` for telemetry health observations. Use root `healthConfig` to open a service probe listener. | [Versioned decoder](../../../approok-core/src/main/java/com/approok/core/telemetry/TelemetryConfig.java) |
| `resourceHistory` | Enable history and select directory, tiers, polling, pending-sample, query, series and disk limits. `gc` controls GC recording. `tcpListenerDetails` controls listener detail history. | [Resource history](../../../approok-examples/src/main/resources/examples/configs/telemetry-resource-history-v1.json) |
| `performance` | Select HTTP and EventBus history, pending buckets, series limits and storage. `resources` supplies per-resource switches and budgets. | [Performance storage](../../../approok-examples/src/main/resources/examples/configs/telemetry-performance-v1.json) |
| `infrastructureHistory` | Select cache and queue samples, rates, worker and producer history. Set per-node resource and worker caps, sampling interval and storage. | [Infrastructure history](../../../approok-examples/src/main/resources/examples/configs/telemetry-infrastructure-history-v1.json) |

For exact accepted fields, types and cross-field limits, consult the versioned decoder and its tests. [TelemetryConfig](../../../approok-core/src/main/java/com/approok/core/telemetry/TelemetryConfig.java) · [Schema tests](../../../approok-core/src/test/java/com/approok/core/telemetry/TelemetryConfigTest.java) · [Initializer placement tests](../../../approok-app/src/test/java/com/approok/app/TelemetryApplicationConfigTest.java)

## Management

`ManagementApp` requires a TLS HTTP listener. Configure its actual `host`, `port`, `rootPath`, `ssl` and `sslConfiguration` under `endPointConfig`. `managementConfig.userFile` selects the Management credential file and defaults to `management/user.wli`. The config bean also declares `managementHost`, `managementPort` and `apiRootPath`. Use the endpoint settings when changing where the process listens. [Management configuration](../../../approok-management/src/main/java/com/approok/management/ManagementConfig.java) · [Deployment and TLS check](../../../approok-management/src/main/java/com/approok/management/ManagementApplication.java)

When `telemetryConfig.events` omits `retentionMs` or `maxRecords`, Management uses `managementConfig.telemetryRetentionMs` (default `86400000` ms) or `managementConfig.telemetryMaxRecords` (`10000`), respectively. Omitting `events.maxBytes` leaves no additional byte cap on this cache. [Retention implementation](../../../approok-management/src/main/java/com/approok/management/TelemetryRetention.java) · [Management reference cluster](../../../approok-examples/management-demo.md)

## Run the example

With the [examples classpath](README.md#run-your-first-configuration), run the following command. Keep the process open and request `http://127.0.0.1:9465/readyz` from a second terminal. The invoice consumer registers the topic named in the file. Expect HTTP 200 and `{"status":"UP"}` once the service is ready. Press Enter in the first terminal to stop it.

```sh
java -cp "$exampleCp" com.approok.examples.observability.PrometheusMetricsExample -c --f approok-examples/src/main/resources/examples/observability/health-invoice.json
```

[PrometheusMetricsExample.java](../../../approok-examples/src/main/java/com/approok/examples/observability/PrometheusMetricsExample.java) · [Health profile](../../../approok-examples/src/main/resources/examples/observability/health-invoice.json) · [Probe lesson](../../../approok-examples/README.md#check-invoice-service-liveness-and-readiness)
