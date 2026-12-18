# AppRook roadmap

AppRook is the open-source release of WiLabs, a Java platform that has run data-heavy workloads at banks and large enterprises since 2020. AppRook 0.1.0 is WiLabs 9.5.36, renamed for open source.

## Release status

| Version | Status |
| --- | --- |
| 0.1.0 | Published on Maven Central. Built for Java 25. [Release notes](docs/developer/release-notes.md) |
| 0.2.x | Source-only development milestones. [Migration from 0.1.0](docs/developer/migrate-0.1.0-to-0.2.0.md) · [0.2.0](docs/developer/release-notes-0.2.0.md) · [0.2.1](docs/developer/release-notes-0.2.1.md) · [0.2.2](docs/developer/release-notes-0.2.2.md) |
| 1.0.0 | In development. The next planned release and the first stable open-source release. Java 21 baseline, with Java 21 and 25 validation. [Migration guide](docs/developer/migrate-to-1.0.0.md) |
| 1.2.0 | Planned follow-up. [Upcoming Releases](README.md#upcoming-releases) · [Scope](#planned-for-120) |

## Conditions for 1.0.0

### Secure defaults and upgrade checks

The development source includes the production and development profiles and mutual TLS for Node TCP and TCP Discovery. HTTP Discovery's production acceptance and migration remain release work. [Profile selection](docs/developer/configs/startup.md) · [Cluster configuration](docs/developer/configs/network.md#cluster-membership-and-peer-connections)

- [ ] Verify authenticated cluster transport, including HTTP Discovery, allowed serialized types, finite message and request limits, and coordinated upgrade and rollback. [Peer authentication](SECURITY.md#authenticate-cluster-communication-peers)
- [ ] Verify the explicit-origin CORS configuration on the final candidate. Cover direct REST and Gateway deployments, preflight, and credentials. [CORS migration](docs/developer/migrate-cors-to-1.0.0.md)
- [ ] Review the security policy for supported versions, peer authentication and coordinated disclosure before release.
- [ ] Verify HTTPS, request body limits, static file confinement, Management access, JWT validation, and the existing Stream and cache correctness checks on the final candidate.
- [ ] Restrict the embedded MQTT broker to loopback and verify that non-loopback and wildcard binds fail before a listener opens. Preserve journal and session behavior. Verify the move to an external TLS broker for remote clients. [MQTT migration](docs/developer/migrate-to-1.0.0.md#mqtt-brokers)
- [ ] Keep health listeners on loopback and verify liveness and readiness with probes executed inside each Pod. Preserve existing cluster telemetry. [Kubernetes health probes](docs/developer/migrate-to-1.0.0.md#kubernetes-health-probes)
- [ ] Disable the Auth encryption and decryption endpoints by default. Give each endpoint a separate opt-in that requires HTTPS, an authenticated caller and permission for that operation. Convert legacy ciphertext offline from a verified backup. [Auth and stored data](docs/developer/migrate-to-1.0.0.md#auth-endpoints-and-stored-data)
- [ ] Include the 19 database and search targets and require full acceptance for 10 in 1.0.0. Document the verified scope of the other nine, and publish the evidence and supported modes for each target. Database TLS is configured through the driver or SDK according to the application developer's deployment requirements. Verify the selected settings and preserve working local and embedded modes. [Data provider migration](docs/developer/migrate-to-1.0.0.md#data-providers)

### Public API and compatibility

- [ ] Provide an AppRook name for each of the 25 public Wi/WiLabs types in distributed modules. Reuse existing AppRook counterparts and retain old names through all 1.x releases.
- [ ] Publish the name mappings and verify each with an old source consumer, a previously compiled consumer and a new-name consumer. Check the corresponding configuration and stored data formats. [Application base types](docs/developer/api/application-base.md)
- [ ] Identify the stable API and mark incubating APIs in the guide and Javadoc. After 1.0.0, make breaking API changes in major releases with a migration guide.

### EventBus benchmark

EventBus is the only benchmark planned for publication with 1.0.0.

- [ ] Repeat the EventBus request/reply benchmark on the final candidate in a single JVM and a two-node deployment. Report throughput and latency percentiles for each topology. Publish source revision, hardware, network, JVM, security settings, commands and raw results. [Benchmark harness](benchmarks/README.md)

### Distribution and release verification

- [ ] Run the Java 21 and Java 25 checks, applicable integration tests and an independent security scan on the final candidate. Link the scan result from the README when available.
- [ ] Prepare one signed set of 1.0.0 artifacts for AppRook Maven (the primary distribution channel) and Azure Maven (the alternative). Verify signatures, matching artifact hashes and standalone Java 21 consumption from each repository using fresh, separate Maven caches. Maven Central distribution for 1.0.0 remains pending. [AppRook Maven](https://maven.approok.com/releases/) · [Azure Maven](https://approokmaven.z16.web.core.windows.net/releases/)
- [ ] Repeat the Core EventBus, Web HTTP and BigQuery JDBC loading checks using the release artifacts. Treat local SNAPSHOT results as preparation for these checks. [Installation checks](docs/developer/migrate-to-1.0.0.md#maven-and-java)

- [ ] Verify that the Starter produces a runnable application and that the Dockerfile builds an image locally. [Example acceptance map](docs/developer/migrate-to-1.0.0.md#example-acceptance-map)

## Planned for 1.2.0

- **Cache benchmark:** compare query latency and write rate as data volume and memory use grow. Cache integrity, recovery and data-loss checks stay in 1.0.0.
- **Method-level scaling benchmark:** compare a synthetic trial-balance workload against PostgreSQL and follow up with the larger K3s runs.
- **Remote access to the embedded MQTT broker:** verify TLS, client identity, topic permissions, persistent session ownership and reconnection before enabling it.
- **Data providers:** continue acceptance for the remaining targets and supported deployment modes.
- **Management.** Log search and pagination, sign-in activity, MQTT List and Flow views, and centralized Prometheus export from Management. Existing application and cluster telemetry remain in 1.0.0.
- **MQTT follow-up.** History, charts, and additional subscription filters.
- **Kubernetes distribution.** Helm charts, ready-built container images and Pod IP health probes.

## Longer-term directions

- Give each module its own getting-started guide, dependency list and runnable example. Standalone Stream packaging is a separate direction.
- Expand Kubernetes and OpenShift deployment guidance and publish production case studies with reproducible measurements.

Propose changes through a pull request or [GitHub Discussions](https://github.com/approok/AppRook/discussions).
