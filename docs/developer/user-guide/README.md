# User Guide

Start with a local Java application. Once it runs, pick the chapter that matches what you're adding to it. Each chapter leads to an existing guide, an architecture note or a lesson you can run.

## Getting started

- [Your first application](first-application.md) — build with Maven, deploy one Java process and check its output.
- [Start your own Maven project](start-a-maven-project.md) — send a greeting on the EventBus, then serve it over HTTP.
- [Application lifecycle](first-application.md#what-happened-during-deployment) — see when the EventBus becomes available and who shuts down the runtime.
- [Java and JSON configuration](../configs/README.md#choose-the-configuration-entry-point) — identify which settings belong to the runtime and which belong to your code.

## Core runtime

- [Contexts, workers and timers](contexts-and-workers.md) — decide where a slow operation belongs and where to deliver its result.
- [Futures and asynchronous results](../../../approok-examples/README.md#combine-asynchronous-results) — combine work and observe completion or failure.

## Messaging and transports

- [The EventBus](../../../approok-examples/README.md#request-and-publish-on-the-eventbus) — compare a request that expects a reply with one-way notices sent to the audit and metrics topics.
- [Queues and workers](../../../approok-examples/README.md#submit-jobs-to-a-queue-worker) — follow the outcome of an invoice job.
- [Broker clients](../configs/services.md#mqtt-and-rabbitmq) — distinguish an embedded MQTT broker, a client and a RabbitMQ bridge.
- [TCP and streams](../../../approok-examples/README.md#stream-a-file-between-two-jvms-over-tcp) — follow a file transfer between two Java processes.

## HTTP, Gateway and clustering

- [HTTP and HTTPS](../../../approok-examples/README.md#compare-http-and-https) — compare two listeners serving the same REST example.
- [Cluster membership](../../../approok-app/docs/architecture/http-discovery-v2.md) — follow how HTTP discovery connects nodes and reports changes.
- [Gateway routing](../../../approok-examples/README.md#route-a-rest-request-through-the-gateway) — see how the Gateway learns a route from a service and forwards a request.

## Cache and data providers

[Query Google BigQuery](../../../providers/provider-bigquery/README.md) with the optional JDBC adapter or the `approok-all` aggregate.

- [Local cache](../../../approok-examples/README.md#query-and-update-a-local-cache) — store inventory and filter it inside one process.
- [Distributed cache](../../../approok-examples/README.md#query-a-distributed-cache) — run the stock query from a node that holds none of the entries.
- [Cache persistence](../../../approok-core/docs/cache-persistence.md) — learn what a node can recover after a restart.
- [Data providers](../configs/services.md#data-providers-and-application-owned-settings) — find the adapter and connection options for your backend.

## Identity and access

- [Sign-in and protected routes](../../../approok-examples/README.md#sign-in-and-call-a-protected-rest-endpoint) — see how a user signs in and calls a protected service.
- [OAuth for service clients](../../../approok-examples/README.md#protect-the-crm-api-with-oauth-client-credentials) — distinguish the permissions to read and write customer records.
- [Delegated access](../../../approok-examples/README.md#delegate-crm-access-with-authorization-code-and-pkce) — follow a user's authorization through the CRM example.

## Management and observability

- [The Management reference cluster](../../../approok-examples/management-demo.md#start-and-inspect) — follow a request across the running nodes.
- [Logs, metrics, traces and health checks](../../../approok-examples/README.md#verify-all-four-signals-for-one-invoice) — see what each signal tells you about the same invoice.
- [Traffic history](../../../approok-examples/management-demo.md#traffic-history) — read Gateway, EventBus and cluster TCP activity over time.
- [Node resource history](../../../approok-examples/management-demo.md#node-resource-history) — follow a node's resource timeline across a restart.
