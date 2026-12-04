# AppRook 0.1.0 release notes · local preview

The first public release candidate includes 37 runtime and aggregate JAR modules and the build parent. The signed packages passed local verification. Maven Central availability and a public release tag are pending.

## Authentication demo migration

Version 0.1.0 removes the legacy demo user repositories and the launchers that depended on them. Build the `approok-examples` module by following the [command-line example guide](../../approok-examples/README.md#run-from-the-command-line), then update demo scripts to use these launchers.

- Use `com.approok.examples.auth.AuthExampleLauncher` for [sign-in and JWT-protected HTTPS](../../approok-examples/README.md#sign-in-and-call-a-protected-rest-endpoint). The launcher creates its own temporary signing key and demo account.
- Use `com.approok.examples.web.RestExampleLauncher` for [HTTP and HTTPS REST requests](../../approok-examples/README.md#compare-http-and-https).
- Use `com.approok.examples.management.ManagementDemoLauncher --smoke` to [verify the local Management cluster](../../approok-examples/management-demo.md#stop-or-run-a-smoke-check).

## Google BigQuery

Add `com.approok.provider:provider-bigquery:0.1.0` alongside `com.approok.provider:provider:0.1.0`, or use `com.approok:approok-all:0.1.0`. The bundled Google JDBC driver loads in isolation from application libraries. [BigQuery setup and query](../../providers/provider-bigquery/README.md)

Nine provider tests passed against the local Jobs API fixture. Google Cloud and Storage Read verification remain pending. Core, the DuckDB adapter and the aggregate passed independent local consumer checks.
