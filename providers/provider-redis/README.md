# Redis and Valkey provider

Use the optional `com.approok.provider:provider-redis:0.1.0` module for expiring UTF-8 string values on a single Redis or Valkey endpoint. Add `com.approok.provider:provider:0.1.0` for the standard builder. Adapter-only applications can call `RedisKeyValueProvider.open` with the same connection options and callback.

Select `ConnectionType.Redis` or `ConnectionType.Valkey` on `DataSourceProviderBuilder.keyValueProvider()`. `KeyValueConnectionOptions` takes the host, port, optional ACL username and password, TLS setting, and connection/command timeout. TLS uses full server identity verification. A null username selects the server’s default user. Give the provider a `Context` to deliver callbacks on that runtime.

- `get` returns an empty `Optional` when the key is missing or expired.
- `put` replaces the value and expiry together.
- `putIfAbsent` uses a single `SET` with `NX` and `PX` and returns whether the write won.
- `close` rejects new commands and completes after the connection and client have shut down. Concurrent closes share the same shutdown.

Each provider owns one connection and has room for 256 operations awaiting callback delivery. A full or closed provider reports new operation failures on the calling thread. Disconnects are reported through the failure callback. Build a fresh provider after a disconnect. If a write loses its connection before the reply arrives, the caller may need to read the key to determine the outcome.

[RedisValkeyExample](../provider/src/test/java/provider/test/RedisValkeyExample.java) takes `Redis` or `Valkey`, a local port and a test key. Set `APPROOK_KV_PASSWORD` for an authenticated endpoint. Run it twice within 15 seconds with the same key to see the second claim refused.

For the opt-in tests, forward dedicated authenticated servers to loopback and set `APPROOK_IT_REDIS_PORT`, `APPROOK_IT_REDIS_PASSWORD`, `APPROOK_IT_VALKEY_PORT` and `APPROOK_IT_VALKEY_PASSWORD`. Run from the repository root.

```sh
mvn -pl :provider-integration-tests -am test -Dtest=RedisValkeyIT,OptionalRedisDependencyTest -Dsurefire.failIfNoSpecifiedTests=false
```
