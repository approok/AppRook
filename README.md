# AppRook

[![JDK 21+](https://img.shields.io/badge/JDK-21%2B-314E63)](#quickstart)
[![Maven build](https://img.shields.io/badge/build-Maven-9C2638)](#build-from-source)
[![License Apache-2.0](https://img.shields.io/badge/license-Apache%202.0-365A74)](LICENSE)

**AppRook 1.0.0 is the current stable release.** Packages target Java 21. Build and consumer checks passed on JDK 21 and 25.

[GitHub Release v1.0.0](https://github.com/approok/AppRook/releases/tag/v1.0.0) · [1.0.0 developer guide](https://approok.com/docs/1.0.0/) · [Javadoc](https://approok.com/javadoc/1.0.0/) · [Download Web API Starter with Auth](https://approok.com/docs/1.0.0/starter/downloads/starter-1.0.0-auth.zip)

[Quickstart](#quickstart) · [Examples](approok-examples/README.md) · [Architecture and configuration](approok-app/docs/README.md) · [Management demo](approok-examples/management-demo.md) · [Roadmap](ROADMAP.md)

## What is AppRook?

AppRook is the open-source release of WiLabs, a Java platform that has run data-heavy workloads at banks and large enterprises since 2020. It is a modular Java framework for building backend services. Start with an application in one JVM and add HTTP routing, cluster discovery, or distributed caching as your services grow. The same runtime supports both standalone and clustered applications.

![AppRook Core runs in one JVM with an EventBus and local cache. In an example cluster, an HTTP gateway, an application service, and a cache store use cluster discovery, EventBus messaging, and distributed caching. Data providers, management, and observability are optional.](docs/images/approok-runtime-and-cluster.png)

## Proven in production

- **Since 2020** in production -generally closed banking systems
- **30+** bank-scale institutions, **100+** large enterprises
- **Up to ~400 nodes** in a single deployment
- **Audited** by bank security teams and Turkey's banking regulator (BDDK)

*AppRook 0.1.0 is WiLabs 9.5.36, renamed for open source. Banks don't allow us to name them.*

## Release notes and roadmap

See the [1.0.0 migration guide](https://approok.com/docs/1.0.0/upgrade/) and [changelog](https://approok.com/docs/1.0.0/release-notes/) for upgrade steps and release history.

The 1.2.0 plan includes the following work.

- Log search and pagination in Management, with visibility into sign-in activity.
- MQTT List and Flow views in Management, plus secure remote access to the embedded MQTT broker.
- Benchmarks for cache query latency and write throughput, and for method-level scaling against PostgreSQL.
- Helm charts, ready-built container images, Pod IP health probes and centralized Prometheus export from Management.

<details>
<summary>Management design previews</summary>

**MQTT Flow** · Design preview · Synthetic data

![MQTT message flow between publishers, brokers, and subscribers](docs/images/1.2.0/mqtt-flow.png)

**Auth Sessions** · Design preview · Synthetic data

![Management view of active sessions and sign-in activity by service](docs/images/1.2.0/auth-sessions.png)

**Log Search** · Design preview · Synthetic data

![Management log search with severity filters, an activity chart, and paginated results](docs/images/1.2.0/log-search.png)

</details>

Follow progress on GitHub. [Milestones](https://github.com/approok/AppRook/milestones) · [Announcements](https://github.com/approok/AppRook/discussions/categories/announcements)

## Runtime and EventBus

Run asynchronous handlers, timers, and queue workers. The EventBus supports request and reply as well as one-way publish. Use it within one JVM or between connected AppRook nodes. [Core module](approok-core/) · [EventBus example](approok-examples/README.md#request-and-publish-on-the-eventbus)

## REST, WebSocket, and Gateway

Serve REST endpoints over HTTP or HTTPS, handle WebSocket messages, and route requests through an AppRook gateway. [Web module](approok-web/) · [Gateway example](approok-examples/README.md#route-a-rest-request-through-the-gateway)

## Cluster discovery and distributed caching

Connect nodes with TCP or HTTP discovery. Use named caches in a single runtime or distribute data across nodes. A runnable example uses HTTP discovery to start a store and a separate client that queries the store remotely. [Discovery guide](approok-app/docs/architecture/http-discovery-v2.md) · [Distributed cache example](approok-examples/README.md#query-a-distributed-cache)

## Data providers

Connect to SQL and NoSQL systems, local filesystems, and object storage through provider modules. [Provider modules](providers/)

## Observability

Scrape application metrics with Prometheus or export request traces to an OpenTelemetry collector. [Observability examples](approok-examples/README.md#scrape-approok-counters-with-prometheus)

## Quickstart

### Use AppRook Core in a Maven project

AppRook 1.0.0 is available from [AppRook Maven](https://maven.approok.com/releases/) and the alternative [Azure Maven](https://approokmaven.z16.web.core.windows.net/releases/). Maven Central publication for 1.0.0 is pending.

Add these entries inside your project's `<project>` element. If you already have a `<repositories>` or `<dependencies>` section, add the corresponding entry there.

```xml
<repositories>
  <repository>
    <id>approok-releases</id>
    <url>https://maven.approok.com/releases/</url>
  </repository>
</repositories>
<dependencies>
  <dependency>
    <groupId>com.approok</groupId>
    <artifactId>approok-core</artifactId>
    <version>1.0.0</version>
  </dependency>
</dependencies>
```

To use Azure Maven, set the repository ID to `approok-azure` and use the Azure Maven URL above.

### Run the bundled example from source

Build this source tree with JDK 21 or 25 and Apache Maven 3.10.0. The resulting AppRook packages target Java 21. Run `mvn -version` to check which JDK Maven is using. Clone the repository and build the examples.

```sh
git clone --branch v1.0.0 https://github.com/approok/AppRook.git
cd AppRook
mvn -pl approok-examples -am package -DskipTests
```

**Windows PowerShell**

```powershell
java -cp 'approok-examples/target/classes;approok-examples/target/dependency/*' com.approok.examples.helloworld.HelloWorld
```

**Linux and macOS**

```sh
java -cp 'approok-examples/target/classes:approok-examples/target/dependency/*' com.approok.examples.helloworld.HelloWorld
```

The example starts and stops a local AppRook application without requiring a database, broker, or credentials.

```text
Hello from AppRook! Application: hello-world
```

## Build from source

Package the full Maven reactor and run the default test suite from the repository root.

```sh
mvn -DskipTests package
mvn test
```

Build outputs are under each module’s `target/` directory. For database-backed tests, see the [SQL integration test guide](providers/docs/sql-integration-tests.md).

## Developer documentation

Follow a stock-tracking service in the [overview](docs/developer/overview/README.md), look up an API in the [API reference](docs/developer/api/README.md), or choose a setting in the [configuration guide](docs/developer/configs/README.md).

## Contributing

See the [contributing guide](CONTRIBUTING.md) for build, test, and pull request instructions. Use the [security policy](SECURITY.md) to report vulnerabilities privately.

## License

AppRook is licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE), [NOTICE](NOTICE), and [Third-party notices](THIRD_PARTY_NOTICES.md).
