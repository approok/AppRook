# Optional cache persistence

Disk persistence and recovery are **disabled by default**. The existing configuration switch is `AppRookConfig.cachePersistenceDirectory`:

| Value | Behavior |
| --- | --- |
| `null` (default) | Use in-memory cache/replication state and normal cluster synchronization. Do not open, lock, restore, or modify an old cache journal. |
| A non-blank directory | Enable disk-backed cache data, replication receipts, pending outbox, and restart recovery from that directory. |

Configure this before deploying the application. Omitting the property from JSON also leaves persistence disabled. Setting it to `null` does not delete existing files.

```java
AppRookConfig config = AppRookConfig.defaultConfig();
// Already disabled by default; this is the explicit form:
config.setCachePersistenceDirectory(null);
```

To opt into recovery deliberately:

```java
config.setCachePersistenceDirectory("data/cache/store-1");
```

With persistence disabled, pending replication is held in memory and does not survive a process crash. Enabling persistence restores cache state and the outbox together with duplicate-suppression receipts. LOCAL cache contents are not journaled.

## Relationship to createOrGetCache

`createOrGetCache` returns the existing named cache from the node's cache registry, including definitions received through cluster synchronization, or creates it when absent. Persistence is a separate, optional backing layer. A directory on disk does not make a cache exist in the cluster and is not consulted in the default mode.

The current implementation checks the local registry; it does not perform a new atomic cluster-wide lookup on every call. If cluster metadata has not arrived yet, concurrent creation requires separate coordination. Disabling disk recovery does not establish an atomic cluster-wide create guarantee.

## When persistence is enabled

The configured root is namespaced by cluster and service/node name. Same-name instances must use separate roots or volumes when they explicitly enable persistence. They can retain the same service name for `CacheGroup.nodeName(...)`; names do not need to be changed to run multiple instances with the default configuration.

Retain a durable node's root and logical name across restarts. The OS lock prevents two live processes from writing its journal. Startup errors are returned through the deployment callback, and a failed deployment releases the persistence resources it acquired. Do not delete an existing journal to bypass a lock error.

Previously the default directory was `.wilabs/cache`, which enabled recovery implicitly. Existing files at that location are now ignored unless that directory is explicitly configured. No automatic migration or deletion is performed. For applications that intentionally rely on crash recovery, set their existing directory before deployment.

## Rolling out partition placement

Choose a new cache name for an opt-in partitioned map. The node checks its existing WAL files at startup, before any application reopens a cache. A legacy cache or queue journal reserves the name for legacy storage. A placement or shard journal reserves it for partitioning. Registration and placement publication also arbitrate simultaneous claims while the node is running.

Keep existing clients on their original names during rollout. Moving existing data requires a separate, validated migration and coordinated client cutover. This phase persists placement and primary fencing metadata. It does not yet enable routed map reads and writes.

When stopping a node, use the application stop callback or `Caching.closeReplicationAsync()` to await directory release before restarting. In-flight placement work drains on its dedicated worker. Pending requests fail when shutdown starts.
