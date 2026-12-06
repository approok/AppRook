# AppRook 0.1.0 release notes

AppRook 0.1.0 is available from Maven Central. The release includes 37 JAR modules and the build parent. To use it in your own project, declare the modules you need at version `0.1.0`. [Core on Maven Central](https://repo.maven.apache.org/maven2/com/approok/approok-core/0.1.0/) · [Source revision](https://github.com/approok/AppRook/commit/cefaea7b5e12fb8491c3951165e6aff16d28dd48)

## Authentication demo migration

Version 0.1.0 removes the legacy demo user repositories and the launchers that depended on them. Build the `approok-examples` module by following the [command-line example guide](../../approok-examples/README.md#run-from-the-command-line), then update demo scripts to use these launchers.

- Use `com.approok.examples.auth.AuthExampleLauncher` for [sign-in and JWT-protected HTTPS](../../approok-examples/README.md#sign-in-and-call-a-protected-rest-endpoint). The launcher creates its own temporary signing key and demo account.
- Use `com.approok.examples.web.RestExampleLauncher` for [HTTP and HTTPS REST requests](../../approok-examples/README.md#compare-http-and-https).
- Use `com.approok.examples.management.ManagementDemoLauncher --smoke` to [verify the local Management cluster](../../approok-examples/management-demo.md#stop-or-run-a-smoke-check).

## Google BigQuery

Add `com.approok.provider:provider-bigquery:0.1.0` alongside `com.approok.provider:provider:0.1.0`, or use `com.approok:approok-all:0.1.0`. The bundled Google JDBC driver loads in isolation from application libraries. [BigQuery setup and query](../../providers/provider-bigquery/README.md)

Nine local provider tests passed. They cover queries against a loopback Jobs API fixture, configuration errors and driver loading. Live Google Cloud queries and Storage Read still need verification. Separate consumer checks resolved Core, the DuckDB adapter and `approok-all` from Maven Central using an initially empty Maven cache.


## Source builds after 0.1.0

AppRook source builds now target Java 21 and run on Java 21 and 25. The existing Maven Central 0.1.0 artifacts require Java 25. [Build from source](../../README.md#quickstart)

## Web settings for 0.2.0

HTTP listeners can opt out of automatic CORS credentials and the additional null origin. REST listeners can opt into real-path confinement for static mounts. Existing configurations retain their original defaults. [HTTP and Gateway configuration](configs/network.md#cross-origin-access)

## Upcoming 0.2.0 BigQuery change

The BigQuery adapter loads the Google JDBC driver from a separate JAR. BigQuery deployments must copy the driver from Maven Central and pass its path as a JVM property before upgrading. [Install the JDBC driver](../../providers/provider-bigquery/README.md#install-the-jdbc-driver) · [Migrate from 0.1.0](../../providers/provider-bigquery/README.md#migrate-from-010)

## Authentication and cipher configuration after 0.1.0

The general JWT provider can require a configured issuer or audience. OTP comparison preserves leading zeros and ignores separator dashes. AuthApp and the cipher CLI can opt in to an explicit RSA transformation. Existing deployments keep their legacy cipher mode by default. [JWT configuration and cipher migration](configs/services.md#identity-and-oauth)
