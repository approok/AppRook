# AppRook changelog

See the [roadmap](ROADMAP.md) for planned releases and their acceptance conditions.

## Unreleased (1.0.0)

AppRook 1.0.0 is in development. The first stable release is subject to final candidate verification.

### Changes in the development source

- AppRook artifacts target Java 21. The source build supports Java 21 and 25.
- Cluster profiles distinguish local development from production settings. Node TCP and TCP Discovery use mutual TLS in Production and Legacy profiles. See the [cluster configuration guide](docs/developer/configs/network.md#cluster-membership-and-peer-connections).
- CORS is disabled by default and enabled policies require explicit origins. See the [CORS migration guide](docs/developer/migrate-cors-to-1.0.0.md).

### Planned release acceptance

- Verify all 25 AppRook type names and retain the corresponding legacy names throughout 1.x.
- Verify the Starter, a local container image build, inside-Pod health checks, and existing cluster telemetry.
- Publish EventBus measurements for a single JVM and a two-node deployment.
- Verify 10 of the 19 database and search targets in full and document the verified scope of the other nine, with individual support evidence.
- Verify signed artifacts and standalone consumers through AppRook Maven and Azure Maven. Maven Central distribution for 1.0.0 remains pending.

[Upgrade preparation and example acceptance](docs/developer/migrate-to-1.0.0.md)

## 0.2.x development milestones

Source-only development history. See the [0.2.0 notes](docs/developer/release-notes-0.2.0.md), [0.2.1 notes](docs/developer/release-notes-0.2.1.md) and [0.2.2 notes](docs/developer/release-notes-0.2.2.md).

## 0.1.0

The initial published open-source release is WiLabs 9.5.36, renamed AppRook. Its Maven Central artifacts require Java 25. [Release notes](docs/developer/release-notes.md)
