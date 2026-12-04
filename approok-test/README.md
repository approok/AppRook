# Manual AppRook examples

From the repository root, run `mvn -pl approok-test -am -DskipTests package`. The examples can then run with `approok-test/target/approok-test-0.1.0-jar-with-dependencies.jar` on the Java classpath.

## TLS and local configuration

Set `APPROOK_EXAMPLE_TLS_PASSWORD`, then run `approok-test\resources\KeyStore.cmd`. Set `APPROOK_EXAMPLE_TLS_STORE` to the absolute path of the generated `approok-test/target/certs/example-tls.jks`. Its alias is `approok-example` and its certificate covers `localhost` and `127.0.0.1`. Keep the password in the environment while launching a test node or HTTPS client.

For the REST examples, invoke `com.approok.test.RestApiByConfigApp -c --f <config-file>`. The HTTP and HTTPS templates are in `resources/configs/` and use port 8080. Run them one at a time or assign different ports. Starting the REST server does not require a directory server. To try the optional directory bind, set `APPROOK_DEMO_LDAP_URL` to an LDAPS endpoint and provide `APPROOK_DEMO_LDAP_BIND_DN` and `APPROOK_DEMO_LDAP_PASSWORD`.

The EventBus example can pass encrypted demo settings to a custom consumer. In that case, provide `APPROOK_DEMO_EVENTBUS_PRIVATE_KEY`, `APPROOK_DEMO_EVENTBUS_ENCRYPTED_USER` and `APPROOK_DEMO_EVENTBUS_ENCRYPTED_PASSWORD`.

## Client examples

| Main class | Arguments and setup |
| --- | --- |
| `com.approok.test.TestHttpClientURLENC` | `<https-url>`. The endpoint receives a URL-encoded POST with synthetic `label` and `message` fields. |
| `com.approok.test.TestProxyApp` | `<proxy-host> <proxy-port> <https-url>` for an HTTP CONNECT proxy. |
| `com.approok.test.ceph.S3Test` | `<endpoint-url> <region> [<bucket> <sample-file>]`. Set `AWS_ACCESS_KEY_ID` and `AWS_SECRET_ACCESS_KEY` for the test account. |
| `com.approok.test.OraclePooltest` | Set `APPROOK_DEMO_ORACLE_USER`, `APPROOK_DEMO_ORACLE_SERVICE` and `APPROOK_DEMO_ORACLE_PASSWORD`. `APPROOK_DEMO_ORACLE_HOST` defaults to `127.0.0.1`. |
| `com.approok.test.CassandraTest` | This legacy class demonstrates Couchbase to YugabyteDB, using the `demo_documents` bucket and `demo_import` table. Supply `APPROOK_DEMO_COUCHBASE_PASSWORD`, `APPROOK_DEMO_YUGABYTE_PASSWORD` and the local `APPROOK_DEMO_RSA_PUBLIC_KEY` and `APPROOK_DEMO_RSA_PRIVATE_KEY` paths. Both database hosts default to `127.0.0.1`. |

To generate a synthetic PDF, run `com.approok.test.pdf.generator.PdfScriber <output-pdf>`, then pass that file to `com.approok.test.pdf.PdfReader` or `com.approok.test.pdf.PdfReaderTb`.

## Companion launchers

The older launchers keep their existing Eclipse main class names. In `approok-app`, `examples.TestDK` starts a server on an ephemeral loopback port and checks a GET query, a form POST, and a multipart upload of a temporary synthetic file. `examples.TCPServerProg` and `examples.TCPClientProg` exchange one sample message over loopback. Start the server first.

For sample launchers that read `resources/certs/example-tls.jks`, set `APPROOK_EXAMPLE_TLS_PASSWORD` and run [the local JKS generator](../approok-app/resources/KeyStore.cmd). Use a working directory with that store under `resources/certs/`. The Stream client also reads `example-stream-public.pem` and the server reads `example-stream-private.pem` from the same directory. To generate a disposable RSA pair with OpenSSL, run these commands from the example working directory.

```shell
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out resources/certs/example-stream-private.pem
openssl pkey -in resources/certs/example-stream-private.pem -pubout -out resources/certs/example-stream-public.pem
```

Received demonstration files are written under `stream-example-output/` in the server's working directory.
