# Live MongoDB and Couchbase tests

[Live MongoDB and Couchbase](../../.github/workflows/live-log-stores.yml) runs a separate Java 21 job for each server. The candidate workflow selects this group for related changes on the queued pull request and on main. The independent schedule still runs daily at 00:53 UTC and supports manual dispatch. Jobs use GitHub-hosted runners and fresh authenticated containers bound to loopback. They have no connection to a local cluster.

| Server | Suite | Minimum cases | Server-specific checks |
| --- | --- | ---: | --- |
| MongoDB 8.0.40 | `MongoDbLogStoreIT` | 17 | SCRAM-SHA-256, replica set, filtered updates and deletion, transaction rollback, shared client recovery after socket loss |
| Couchbase Community 7.6.2 | `CouchBaseLogStoreIT` | 15 | Bucket CRUD, SQL++ queries, invalid credentials, cluster reacquisition, delayed SDK disconnect |

Both suites use the provider builder and the logging application's built-in store. They check batch writes, filtered reads, replay, admission limits, event loop responsiveness, rejected scheduling and shutdown. MongoDB and Couchbase are direct dependencies of the aggregate provider. These jobs exercise that consumer with its drivers present. They do not verify TLS, multi-node failover or transactions on Couchbase.

## Run one suite

Use Java 21 or 25, Maven and PowerShell 7. Forward only the required ports to `127.0.0.1`. Supply credentials through the test process environment. Use a disposable instance with synthetic data and exclusive access. The tests change server settings and delete test data. Never point them at a shared service.

### MongoDB

Start a single-node replica set named `approok-it` with authentication, a key file and `enableTestCommands=1`. Wait for a writable primary. The test account authenticates against `admin` and needs access to temporary databases and the command failpoints. The workflow creates the account inside the isolated container.

Set `APPROOK_IT_MONGODB_PORT`, `APPROOK_IT_MONGODB_USER` and `APPROOK_IT_MONGODB_PASSWORD`. Then run

```powershell
pwsh -NoProfile -File providers/scripts/test-log-store.ps1 -Server mongodb
```

The existing direct Maven test still accepts a port alone for an isolated replica set without authentication.

### Couchbase

Use an approved, uninitialized Community 7.6.2 container. Set the following variables in the same process environment.

| Variable | Value |
| --- | --- |
| `APPROOK_IT_COUCHBASE_MANAGER_PORT` | Local port for 8091 |
| `APPROOK_IT_COUCHBASE_QUERY_PORT` | Local port for 8093 |
| `APPROOK_IT_COUCHBASE_KV_PORT` | Local port for 11210 |
| `APPROOK_IT_COUCHBASE_USER` | Temporary administrator name |
| `APPROOK_IT_COUCHBASE_PASSWORD` | Temporary administrator password |

Run setup once per fresh node. It configures the data, index and query services, advertises the forwarded ports, creates the `approok-logs-it` bucket and waits for an indexed query. During testing the suite temporarily routes queries through a local delay proxy.

```powershell
pwsh -NoProfile -File providers/scripts/setup-couchbase.ps1
pwsh -NoProfile -File providers/scripts/test-log-store.ps1 -Server couchbase
```

## Check the result

The runner removes the selected suite's old XML report before Maven starts. It fails if Maven fails, the new report is absent, the number of tests is below the minimum, or any case is skipped or unsuccessful. Check `approok-log/target/surefire-reports` locally. Each hosted job uploads the suite XML and `tested-revision.txt` in its `live-<server>-java-<version>` artifact. Stop the forwarding process and dispose of the test instance and credentials after a local run.
