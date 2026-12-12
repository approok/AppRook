# Redis and Valkey provider

Use the optional `com.approok.provider:provider-redis:0.1.0` module for expiring UTF-8 string values on a single Redis or Valkey endpoint. Add `com.approok.provider:provider:0.1.0` for the standard builder. Adapter-only applications can call `RedisKeyValueProvider.open` with the same connection options and callback.

Select `ConnectionType.Redis` or `ConnectionType.Valkey` on `DataSourceProviderBuilder.keyValueProvider()`. `KeyValueConnectionOptions` takes the host, port, optional ACL username and password, TLS setting, and connection/command timeout. TLS uses full server identity verification. A null username selects the server’s default user. Give the provider a `Context` to deliver callbacks on that runtime.

- `get` returns an empty `Optional` when the key is missing or expired.
- `put` replaces the value and expiry together.
- `putIfAbsent` uses a single `SET` with `NX` and `PX` and returns whether the write won.
- `close` rejects new commands and completes after the connection and client have shut down. Concurrent closes share the same shutdown.

Each provider owns one connection and has room for 256 operations awaiting callback delivery. A full or closed provider reports new operation failures on the calling thread. Disconnects are reported through the failure callback. Build a fresh provider after a disconnect. If a write loses its connection before the reply arrives, the caller may need to read the key to determine the outcome.

[RedisValkeyExample](../provider/src/test/java/provider/test/RedisValkeyExample.java) takes `Redis` or `Valkey`, a local port and a test key. Set `APPROOK_KV_PASSWORD` for an authenticated endpoint. Run it twice within 15 seconds with the same key to see the second claim refused.

## Live tests

The [Live Redis and Valkey workflow](../../.github/workflows/live-redis-valkey.yml) runs Redis 7.2.17 and Valkey 8.1.13 in separate GitHub-hosted jobs on Java 21 and 25. It runs on relevant pull requests and pushes to `main`, nightly at 00:37 UTC and on manual dispatch. Each job starts a disposable server with a random password and publishes its tested revision and Surefire reports under `live-<server>-java-<version>`.

For a local run, forward a dedicated authenticated server to `127.0.0.1`. Set the variables for that server in the test process environment and run the matching command from the repository root.

| Server | Environment variables | Command |
| --- | --- | --- |
| Redis | `APPROOK_IT_REDIS_PORT`, `APPROOK_IT_REDIS_PASSWORD` | `pwsh -File providers/scripts/test-redis-valkey.ps1 -Server redis` |
| Valkey | `APPROOK_IT_VALKEY_PORT`, `APPROOK_IT_VALKEY_PASSWORD` | `pwsh -File providers/scripts/test-redis-valkey.ps1 -Server valkey` |

The nine live scenarios cover UTF-8 values, replacement, expiry, competing conditional writes, authentication, timeout, connection loss and recovery with a fresh provider, shutdown, callback context, tracing and backpressure. The fixtures use password authentication over loopback. TLS certificate verification needs a separate TLS-enabled fixture. Two additional tests check that the builder reports a missing optional adapter for either connection type. The script requires fresh reports for both suites and fails on missing cases, skips or failures.

To run both servers in one Maven invocation, set all four variables and omit the `approok.it.keyvalue` selector.

```sh
mvn -pl :provider-integration-tests -am test -Dtest=RedisValkeyIT,OptionalRedisDependencyTest -Dsurefire.failIfNoSpecifiedTests=false
```
