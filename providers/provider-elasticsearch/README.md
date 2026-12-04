# Elasticsearch log search provider

Add `com.approok.provider:provider-elasticsearch` alongside
`com.approok.provider:provider` at the same version. The opt-in adapter uses
AppRook's existing Jackson dependency and the Java 25 HTTP client.

```java
var settings = new LogSearchConnectionOptions(
        URI.create("https://elasticsearch.example.com:9200"), "approok-logs")
        .withBasicAuth(System.getenv("ES_USER"), System.getenv("ES_PASSWORD"));

DataSourceProviderBuilder.logSearchProvider()
        .setContext(context)
        .setConnectionType(ConnectionType.Elasticsearch)
        .setConnectionOptions(settings)
        .build(onProviderReady);
```

Build creates a client. The first request checks connectivity and authentication.
Basic authentication requires HTTPS or a direct numeric loopback HTTP endpoint.
HTTPS uses the JVM trust store. Call `createIndex` once to provision the fixed
log mapping in a dedicated index. Submit an existing `Log.toJson()` record with
`index(stableId, log.toJson(), handler)`. The callback acknowledges search
visibility. Reusing an ID produces a conflict and keeps the original event.
IDs accept letters, digits, underscores and hyphens, up to 128 characters.
Each request can occupy up to 64 KiB. AppRook event JSON can nest up to 64 levels.
The existing logger output configuration remains selectable as usual.

```java
var query = new LogSearchQuery("payment gateway", Set.of(LogLevel.ERROR),
        "checkout-42", "checkout-service", fromMillis, toMillis, 25, null);
provider.search(query, onPage);
```

All analyzed search words must match. Level, tracking ID and producer name or
host use exact matching. The time range includes its start and excludes its
end. Results are ordered by descending timestamp and ascending stable ID, so
records with the same timestamp page consistently. Use `query.after(page.next())`
for the next page until `next()` returns null. Each request sees the live index,
so newly indexed records may affect subsequent pages. The page size is 1–100.

Operations run outside the AppRook event loop. The provider admits up to 32
operations with callbacks still pending. Close drains accepted requests and
closes the HTTP client. The close callback runs independently of the context and
reports a timeout after 30 seconds while transport cleanup continues.

## Live fixture

Supply `APPROOK_IT_ES_URL`, `APPROOK_IT_ES_USER` and `APPROOK_IT_ES_PASSWORD`
for a dedicated authenticated Elasticsearch test service. The suite creates and
deletes uniquely named test indices. It needs create, index, search and delete
rights in the `approok-es-it-*` prefix.

```powershell
mvn -pl :provider -am test '-Dtest=ElasticsearchLogSearchIT' '-Dsurefire.failIfNoSpecifiedTests=false'
```
