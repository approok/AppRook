# AppRook developer documentation

New to AppRook? [Read the Overview](overview/README.md), [run the bundled example](user-guide/first-application.md) or [start your own Maven project](user-guide/start-a-maven-project.md). Build the bundled examples from this source tree with JDK 21 or 25 and Maven. The Maven Central quickstart uses JDK 25 for the published AppRook 0.1.0 artifacts. [AppRook architecture](../../approok-app/docs/README.md)

Maven resolves AppRook 0.1.0 from Maven Central. Add Core to your own project, or use the source checkout to run the bundled examples. [0.1.0 release notes](release-notes.md)

This is the AppRook 1.0.0 source tree. Earlier changes are described in the [0.2.0 candidate release notes](release-notes-0.2.0.md). See the [upgrade guide](migrate-0.1.0-to-0.2.0.md) for deployment changes. The [0.2.1 candidate release notes](release-notes-0.2.1.md) describe the optional Snowflake adapter in the AppRook 0.2.1 source tree. The [0.2.2 development notes](release-notes-0.2.2.md) cover Gateway load balancing.

## AppRook 1.0.0 guides

- [Release notes](release-notes-1.0.0.md) · [Upgrade guide](migrate-to-1.0.0.md) · [Java API migration](migrate-to-1.0.0.md#java-type-names)
- [Auth session cutover](configs/services.md#retire-session-tokens-without-an-expiration) · [Snowflake configuration](../../providers/provider-snowflake/README.md#configuration)
- [Transport settings](configs/network.md#inbound-frame-limits-and-memory) · [Transport API](api/README.md#cluster-transport-api) · [Kubernetes reference](../../approok-examples/deployment/kubernetes/README.md)
- [Web API Starter instructions](../../approok-web/starter/README.md.in) · [Maven setup](user-guide/start-a-maven-project.md)

## Overview

[What is AppRook?](overview/README.md) follows a stock tracker from one Java process to a service that shares data with another. Read [why AppRook was created](overview/README.md#why-approok-was-created), see [what changes when someone else needs access](overview/README.md#when-someone-else-wants-to-use-your-app), or explore the [long-term vision](overview/README.md#what-i-hope-lasts).

## User Guide

Learn how an application runs and how its parts fit together. [Browse the User Guide](user-guide/README.md)

- [Getting started](user-guide/README.md#getting-started) · [Core runtime](user-guide/README.md#core-runtime)
- [Messaging and transports](user-guide/README.md#messaging-and-transports) · [HTTP, Gateway and clustering](user-guide/README.md#http-gateway-and-clustering)
- [Cache and data providers](user-guide/README.md#cache-and-data-providers) · [Identity and access](user-guide/README.md#identity-and-access)
- [Management and observability](user-guide/README.md#management-and-observability)

## How-to guides

Find a task, run it and check the result. [Browse the How-to guides](how-to/README.md)

- [Configure and run an application](how-to/README.md#configure-and-run-an-application) · [Send messages and process jobs](how-to/README.md#send-messages-and-process-jobs)
- [Expose and connect services](how-to/README.md#expose-and-connect-services) · [Store and query data](how-to/README.md#store-and-query-data)
- [Protect an endpoint](how-to/README.md#protect-an-endpoint) · [Diagnose and test a service](how-to/README.md#diagnose-and-test-a-service)

## API Reference

Look up method contracts, callback timing, HTTP paths and response codes. [Browse the API Reference](api/README.md)

- [Core Java APIs](api/README.md#core-java-apis) · [Messaging APIs](api/README.md#messaging-apis)
- [Cache and provider APIs](api/README.md#cache-and-provider-apis) · [Gateway and Management HTTP APIs](api/README.md#gateway-and-management-http-apis)

## Configs

[Run your first configuration](configs/README.md#run-your-first-configuration), then look up where a setting belongs, which values it accepts and what happens when you omit it. [Browse Configs](configs/README.md)

- [Startup files and application types](configs/startup.md) · [Runtime, EventBus and cache](configs/runtime-and-cache.md)
- [Cluster, HTTP and Gateway](configs/network.md) · [Services, clients and providers](configs/services.md)
- [Observability and Management](configs/operations.md)
