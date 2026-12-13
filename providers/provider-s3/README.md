# S3 object storage provider

Add `com.approok.provider:provider-s3` at the same version as
`com.approok.provider:provider` to use S3 with the standard AppRook builder.
The optional adapter uses the AWS SDK for Java and runs file and network I/O on
its own bounded worker. Operations report results through AppRook handlers.
Build one provider per bucket and close it before stopping the application context.

```java
var options = ObjectStorageConnectionOptions.aws("example-test-bucket", "eu-west-1");
DataSourceProviderBuilder.objectStorageProvider()
        .setContext(context)
        .setConnectionType(ConnectionType.S3)
        .setConnectionOptions(options)
        .build(onProviderReady);
```

AWS uses the SDK's default credentials chain. If you use web identity or a
profile that assumes a role through AWS STS, add `software.amazon.awssdk:sts`
to the application. For an IAM Identity Center profile add
`software.amazon.awssdk:sso` and `software.amazon.awssdk:ssooidc`. Use the SDK
version declared by this adapter. For Ceph RGW use
`ObjectStorageConnectionOptions.s3Compatible(bucket, region, endpoint, accessKeyId, secretAccessKey)`.
Read credentials from the environment or a secret store. Use an HTTPS endpoint
for a deployed gateway. An adapter-only application can call
`S3ObjectStorageProvider.open(options, context, handler)` directly.

- `put(key, source, handler)` streams the file from disk.
- `get(key, destination, handler)` streams into a sibling temporary file and
  replaces the destination atomically after success. Supply an existing writable
  parent directory on a filesystem with atomic rename support.
- `head` reads size and content type. `delete` removes the object's current
  contents according to the bucket's versioning policy.
- `beginMultipartUpload` starts an unpublished upload. Upload each numbered
  part from its own file via `uploadPart`, starting at 1 with consecutive part
  numbers. Call `complete` to publish the
  acknowledged parts or `abort` to discard them. Each part except the last must
  be at least 5 MiB on S3.
- `close` drains accepted I/O, aborts uploads tracked by the provider, and
  closes the SDK client. The close callback runs independently of the AppRook
  context. After 30 seconds it reports a timeout, and the worker retains the
  client until the outstanding I/O and cleanup finish. A cleanup failure
  inside the deadline is returned to the caller.

## Integration tests

The opt-in test class exercises the public builder, file round trips,
destination preservation after a failed download, multipart completion, remote
abort and shutdown cleanup. It uses an independent SDK client to check for
parts and unfinished uploads.

```powershell
mvn -pl :provider -am test '-Dtest=S3ObjectStorageIT' '-Dsurefire.failIfNoSpecifiedTests=false' '-Dapprook.it.s3.backend=ceph'
```

Choose a fixture and pass its settings via the test process environment.

| Backend | Test setup |
| --- | --- |
| `rustfs` | Disposable RustFS server. Set `APPROOK_IT_RUSTFS_ENDPOINT` to `http://127.0.0.1:<port>` and supply test-only `APPROOK_IT_RUSTFS_ACCESS_KEY` and `APPROOK_IT_RUSTFS_SECRET_KEY`. The suite creates and deletes its own bucket. |
| `ceph` | Dedicated RGW bucket. Set `APPROOK_IT_CEPH_S3_BUCKET`, `APPROOK_IT_CEPH_S3_ENDPOINT`, `APPROOK_IT_CEPH_S3_ACCESS_KEY` and `APPROOK_IT_CEPH_S3_SECRET_KEY`. |
| `aws` | Dedicated existing AWS S3 bucket with versioning disabled. Set `APPROOK_IT_AWS_S3_BUCKET`, `AWS_REGION`, `AWS_IGNORE_CONFIGURED_ENDPOINT_URLS=true` and a working default SDK identity, for example `AWS_PROFILE`. |
| `moto` | Disposable Moto server on loopback. Point `AWS_ENDPOINT_URL_S3` at `http://127.0.0.1:<port>` and supply test-only `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY`. The suite creates and deletes its own emulator bucket. |

External test identities need bucket inspection and listing, object
read/write/delete, and multipart create, upload, complete, list and abort
permissions. AWS mode also checks the bucket's versioning configuration.
Tests use a randomly generated key prefix and clean up their own objects and
multipart uploads. AWS mode uses the actual AWS service, and Moto mode exercises
the AWS client configuration against an emulator.

To reproduce the [hosted checks](../../.github/workflows/live-search-storage.yml),
use the RustFS settings above and run from the repository root.

```powershell
pwsh -NoProfile -File providers/scripts/test-search-storage.ps1 -Server rustfs
```

The suite verifies that an invalid signature receives HTTP 403 before running
seven integration tests. These include reading an overwritten object after
reopening the provider and bounding pending callbacks. Four separate shutdown
tests use a simulated transport. One consumer test checks that the base builder
works without the S3 adapter and AWS SDK.

The workflow runs RustFS 1.0.7 on Java 21 and 25 for relevant pull requests
and pushes to main, nightly and on manual dispatch. Each hosted job starts a
fresh container on loopback and uploads the tested revision and Surefire XML
in `live-rustfs-java-<version>`. Missing, incomplete or skipped suites fail the
check. This validates S3 compatibility. Real AWS S3 requires a separate
authorized run in `aws` mode.
