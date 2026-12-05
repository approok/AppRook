# Send an invoice through the RabbitMQ EventBus bridge

Use JDK 21 or 25, Maven and a development RabbitMQ broker. These commands load the [sample topology](src/main/resources/examples/rabbitmq/definitions.json) into a dedicated vhost and use RabbitMQ's default loopback guest account.

```powershell
rabbitmqctl import_definitions approok-rabbitmq/examples/src/main/resources/examples/rabbitmq/definitions.json
rabbitmqctl set_permissions -p approok-invoices guest '.*' '.*' '.*'
$env:RABBITMQ_HOST = '127.0.0.1'
$env:RABBITMQ_USER = 'guest'
$env:RABBITMQ_PASSWORD = 'guest'
mvn -pl approok-rabbitmq/examples -am package
$cp = 'approok-rabbitmq/examples/target/classes;approok-rabbitmq/examples/target/dependency/*'
java -cp $cp com.approok.examples.rabbitmq.RabbitMqInvoiceExample
```

The launcher sends an EventBus request to `billing.invoice.submit` and checks the broker confirm. A worker processes the invoice, then the bridge sends a separate notification to `billing.invoice.processed`. The launcher verifies the same invoice ID in both messages.

Copy [invoice.json](src/main/resources/examples/rabbitmq/invoice.json) and pass `-c --f <path-to-config.json>` to set the broker and addresses. In `application.rabbitmq.eventBusBridge`, `publish` maps EventBus request addresses to publisher aliases and message ID fields. `notify` maps a RabbitMQ subscription alias to an EventBus notification address. The sample uses the bundled mappings for a saved config without the bridge block. For TLS, set `tls.enabled` and optionally `tls.caFile` for a private PEM CA bundle. The client verifies the broker hostname.

Applications add `com.approok:approok-rabbitmq`. Build the client with `RabbitMqConfig.of(...)` or its Java builder, then await `RabbitMqClient.start()`. `RabbitMqEventBusBridge.start(...)` binds the JSON routes to the started client and the supplied delivery handlers. `eventBus.requestNoneQueue(...)` returns the broker publication receipt. A successful processing future acknowledges the job and a non-null JSON result also sends a best-effort EventBus notification. A failed future rejects the job according to the broker dead-letter policy. Use stable IDs and make job processing idempotent. Close the bridge before closing the client and the AppRook context.

Run the broker integration tests explicitly. For a non-default test endpoint set `RABBITMQ_TEST_HOST`, `RABBITMQ_TEST_PORT`, `RABBITMQ_TEST_USER` and `RABBITMQ_TEST_PASSWORD`. Set `RABBITMQ_TEST_TLS_PORT` and `RABBITMQ_TEST_TLS_CA` to include the certificate hostname test.

```powershell
mvn -pl approok-rabbitmq -am '-Dtest=RabbitMqInvoiceIT' '-Dsurefire.failIfNoSpecifiedTests=false' test
```
