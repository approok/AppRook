# AppRook roadmap

AppRook is the open-source release of WiLabs, a Java platform that has run in production at banks and large enterprises since 2020. AppRook 0.1.0 is WiLabs 9.5.36, renamed for open source. The version number starts low because the open-source project is new, not because the code is.

This page says where the open-source project is going and what has to be true before we call it 1.0. It is updated in the same pull requests that change the plan. Questions and suggestions are welcome in [GitHub Discussions](https://github.com/approok/AppRook/discussions).

## Where we are now

| Version | Status |
| --- | --- |
| 0.1.0 | Published on Maven Central. Same code as WiLabs 9.5.36, built for Java 25. |
| 0.2.0 | Release candidate, source only. Java 21 baseline, opt-in hardening for cluster transport, frame limits, CORS, ciphers and JWT. [Release notes](docs/developer/release-notes-0.2.0.md) · [Migration from 0.1.0](docs/developer/migrate-0.1.0-to-0.2.0.md) |
| 0.2.1 | In development. Snowflake provider. [Release notes](docs/developer/release-notes-0.2.1.md) |
| 0.2.2 | In development. Load-aware gateway balancing. [Release notes](docs/developer/release-notes-0.2.2.md) |

## Conditions for 1.0

There won't be a 0.3, 0.4 and so on just to count up. When the four conditions below are met, the next release is 1.0: the first stable open-source release of a platform that is already in its sixth year in the field.

### 1. Secure by default

In production, AppRook nodes talk to each other over AppRook discovery with TLS. Today the open-source build keeps the 0.1.0 wire format and transport settings by default, and the protections are opt-in (see [SECURITY.md](SECURITY.md)). For 1.0 the open-source defaults should match how AppRook actually runs:

- [ ] When a cluster listener binds to anything other than localhost, TLS (preferably mutual TLS) and the allowed serialized type list are on by default. Turning them off is an explicit setting.
- [ ] One-line `production` and `development` profiles, so local experiments stay simple and deployments start safe.
- [ ] A documented upgrade path from 0.1.0 and 0.2.x clusters.
- [ ] SECURITY.md covers the threat model, supported versions and how fixes are announced.
- [ ] An independent scan (for example CodeQL or OSV-Scanner) runs in CI and its result is visible in the README.

### 2. Naming cleanup

The code still carries names from WiLabs, such as `WiApplication`, `WiLabsConfig` and the `WiTelemetry*` classes.

- [ ] Public `Wi*` and `WiLabs*` types are renamed to AppRook names.
- [ ] Where a rename touches public API, the old name stays as a deprecated alias for one release and the migration guide lists it.

### 3. Published benchmarks

We don't publish performance numbers without a published method. Each benchmark below ships with its code, hardware, configuration and raw results, so anyone can rerun it.

- [ ] **EventBus mesh:** messages per second and p50/p99 latency as the cluster grows, local and remote calls measured separately.
- [ ] **Cache queries:** query latency and write rate as the record count and memory grow, and behavior when a node drops.
- [ ] **Method-level scaling:** a synthetic month-end trial balance job, total time by row count, consumer count and node count, compared with doing the same job in a single database.

### 4. Stable 0.2 APIs

- [ ] The public APIs introduced or changed in 0.2.x are reviewed and frozen.
- [ ] Anything not ready to freeze is marked as incubating in the docs and Javadoc.
- [ ] From 1.0 on, breaking changes follow semantic versioning: only in a major release, with a migration guide.

## After 1.0

These are directions, not commitments:

- **Use one module without the rest.** AppRook is one platform, and its modules (Stream, the distributed cache, the queue manager, MQTT, consolidated logging and management) can also be used on their own. We want adopting a single module to be easy: its own getting-started guide, a small dependency footprint and an example that runs without the rest of the platform. We start with `approok-stream`, a programmable distribution chain (relay, fan-out, per-link processing, completion policies). The distributed cache is next.
- **Running on Kubernetes and OpenShift.** A guide based on how AppRook runs in large production clusters.
- **More case studies** from production workloads, with numbers only where we can show how they were measured.

## How this roadmap changes

Changes to this file go through pull requests like any other change. If you think something is missing or in the wrong order, open a discussion in the Ideas category.
