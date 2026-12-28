# AppRook 1.0.0 release notes (draft)

AppRook 1.0.0 targets Java 21. Use version `1.0.0` for the `com.approok:approok-build` parent, `com.approok:approok-core`, and all selected AppRook modules and providers.

## Application changes

- The HTTP Quickstart starts a loopback listener. The Web API Starter generates a standalone Maven project from a service name and route. Enable Auth to generate a local OAuth authorization server and protected HTTPS routes. Use the `client_credentials` flow to obtain an expiring access token before calling those routes. [Web API Starter instructions](../../approok-web/starter/README.md.in)
- Existing Wi and WiLabs API names remain available alongside their AppRook counterparts. If your code calls `getDeclaredMethod` on the legacy Web decoder or encoder, look up inherited methods on the superclass.
- Use `AppRookCacheConfig` for new cache configurations. Existing `WiCacheConfig` implementations remain supported throughout 1.x. A delayed response to a closed cache no longer marks a new cache with the same name as ready.
- The Management console updates sign-in, navigation, overview metrics and node comparisons. Keep Management and App on the same version.
- Upgrade every node that participates in the same telemetry cache during one coordinated maintenance window. Pause telemetry activity while the participants change version. Verify cluster membership, telemetry queries and counters before resuming. If you roll back, return the entire participating group to the previous build and use its compatible telemetry recovery procedure.

## Deployment and requests

- Production is the default. Select Development explicitly for local work or Legacy for a planned migration. Unknown or conflicting settings stop startup. Configure key store and trust store passwords separately, even when their values match. Provision an identity for each member.
- Use `SecurityProfile.forDeployment(application)` to inspect the active profile. Configured OTLP tracing starts on a worker after deployment succeeds and before the deployment callback.
- Production and Legacy TCP clusters require mutual TLS for Node and Discovery. The first EventBus request waits for Node channel setup. Register application message types before startup and review per-channel frame limits, the shared memory budget and the Discovery reserve. [Transport settings](configs/network.md#inbound-frame-limits-and-memory) · [Transport API](api/README.md#cluster-transport-api)
- The five-member Kubernetes reference runs Discovery, Auth, Gateway and two REST members with a local Java 21 image, in-Pod health checks and optional REST-to-Auth session validation. HTTP Discovery binds membership to the verified certificate identity. See the [Kubernetes start-up contract](../../approok-examples/deployment/kubernetes/config-contract.md#launch-the-five-members) for role-specific launchers and the optional validation route.
- EventBus reports a failed request when no consumer is available, a remote handler fails, or a queue policy removes the request. It skips expired requests before dispatch.
- REST returns HTTP 413 before dispatch when a configured body limit is exceeded. CORS is off by default. Set explicit origins on Gateway for proxied routes and on REST for direct access. Enable credentials only where needed.

## Authentication and providers

- Auth declares Jackson Databind directly and resolves Jackson 2.18.12 by default. Confirm the resolved dependency tree on the selected release package if your application manages Jackson versions.
- New session tokens require a signed expiration. Supply an expiration when calling `generateToken` directly. Password authentication uses PBKDF2. Plan a bounded upgrade or reset for legacy credentials. Logout returns HTTP 501 when server-side token management is disabled and HTTP 204 after successful managed logout. Revocation stays effective through the signed token expiration. Expired revocation records are cleared. [Auth settings](configs/services.md#identity-and-oauth)
- To retire legacy session tokens without an expiration, first upgrade every Auth instance and every embedded or standalone JWT validator. `authOptions.rejectTokensWithoutExpiry` defaults to `false`. After every validator supports the option, explicitly set it to `true` on each validator and keep it in that validator’s restart configuration. Users with sessions that have no expiration must sign in again once the option is enabled. [Auth cutover guide](configs/services.md#retire-session-tokens-without-an-expiration) · [AuthOptions source](../../approok-security/src/main/java/com/approok/security/AuthOptions.java)
- Successful token validation and claim-update responses keep `expiresAt` and `issuedAt`. Missing dates are returned as JSON `null`. Dates that are present keep their ISO format. With the default compatibility setting, an otherwise valid older token without an expiration can still receive HTTP 200. With the cutover option enabled, it receives HTTP 401.
- OAuth returns HTTP 503 if the password worker queue cannot accept the authentication request. An incorrect password still returns HTTP 401.
- Use consistent MongoDB `tls` and `ssl` values. The aggregate provider resolves Sync Driver 4.7.2 through `provider-mongodb`. Check the effective driver for the dedicated, aggregate, logging and all-in-one consumers on the selected release package. [MongoDB connection settings](configs/services.md#data-providers-and-application-owned-settings)

AppRook Maven and Azure Maven are the intended distribution channels. Maven Central distribution is deferred.

## Snowflake

To query Snowflake, declare `com.approok.provider:provider-snowflake:1.0.0` alongside your AppRook dependencies. The adapter brings in Snowflake JDBC 4.4.1. Applications using `approok-all` also need this explicit dependency. See [Snowflake connection settings](../../providers/provider-snowflake/README.md#configuration).

## Gateway load balancing

Set `loadBalancingPolicy` to `LEAST_LOADED_OF_TWO` to choose the less busy of two eligible upstreams. The default remains `RANDOM`.

Enable `rerouteOnEndpointQueueFull` to let the Gateway try another endpoint with spare capacity when the selected endpoint's queue is full. This applies only before the Gateway sends the request upstream. The option is off by default. See [Gateway settings](configs/network.md#gateway).

## HTTP Discovery V2

When both peers support long polling, a joining node can wait for a status change for up to two seconds per request. The overall join deadline still applies. Older peers continue to use the original status requests. See the [Discovery protocol](../../approok-app/docs/architecture/http-discovery-v2.md).

The shutdown fix cancels active and queued join timers before closing the Discovery client loop.

## Communication examples

The Gmail and SMTP launchers now read account settings and addresses at startup. Update scripts that relied on company-specific values. The two unused tax declaration examples have been removed.

## Upgrade guides

AppRook Maven and Azure Maven are the intended distribution channels. Maven Central distribution is deferred.

The [0.2.0 Maven setup](https://github.com/approok/AppRook/releases/tag/v0.2.0) remains available for the published stable release.

The 1.0.0 upgrade guide covers Java API mappings and provider settings. Its standalone projects check Core startup, Web HTTP responses, and isolated BigQuery JDBC loading. Use the 1.0.0 Maven steps once signed packages are available. [Developer guide](README.md) · [Upgrade guide](migrate-to-1.0.0.md) · [Java API migration](migrate-to-1.0.0.md#java-type-names) · [Core Maven consumer](user-guide/start-a-maven-project.md#create-the-application) · [HTTP example](how-to/serve-a-greeting.md)

## Development history

The [0.2.1 draft](release-notes-0.2.1.md) and [0.2.2 development notes](release-notes-0.2.2.md) document earlier work on Snowflake and Gateway. Use the 1.0.0 dependency version and settings above.
