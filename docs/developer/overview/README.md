# What is AppRook?

A small backend can leave you with years of maintenance. You pick a cache, set up logging and give your services a way to find each other. Your team owns the connections between those pieces for as long as people use the application. AppRook is a Java framework that takes on some of that work. Its messaging and cache run inside your application and share the runtime's knowledge of which services are in the cluster.

## Why AppRook was created

AppRook was shaped by a problem its founder saw repeatedly in more than twenty years of building software and running a software company. Getting a cache, a logging system and a set of services to work together was only the beginning. Each time a tool was upgraded, its connections to the others had to be checked. Each new developer had to learn how the pieces fit together.

The idea for AppRook took shape around 2016, and development began about five years later. The framework was designed to take on more of that upkeep and give teams more time to build the features their users needed.

## Start with one process

Say you're building a stock tracker. The first version runs on your laptop and flags items with fewer than five units left. You can do that with `approok-core`. Its cache lives in your Java process, so you can store quantities and query them without starting a cache server. [Local stock example](../../../approok-examples/README.md#query-and-update-a-local-cache)

Now suppose a separate reporting service needs that low-stock list. In a clustered setup, you choose the node that holds the stock cache and tell the reporting service how to join the cluster. Once it joins, it learns where the cache lives. AppRook sends its query to the store and returns the matching items. The reporting service can keep its own cache empty. [Distributed stock example](../../../approok-examples/README.md#query-a-distributed-cache)

This is what *compact* means in practice. The cache can use the cluster you've already configured. You own the stock rule and decide where the data belongs. AppRook handles finding the store and getting the query there. You can add `approok-web` when you need HTTP and choose a provider when you need an external data store. [AppRook modules](../../../README.md#data-providers)

## When someone else wants to use your app

A colleague asks if their reporting app can read your stock levels. You want to let that app see quantities while keeping it from changing them. How can you verify its permissions before giving it access?

The CRM example applies that rule to customer records. Its configuration requires `customers.read` for `GET /customers` and `customers.write` for `POST /customers`. The test calls both routes with the same read-only OAuth client token, directly and through the Gateway. In both cases the read succeeds with `200 OK` and the write returns `403 Forbidden`. You choose which permissions the client receives. AppRook enforces them on each route. Run the test to verify the access rules in the example. [Route permissions](../../../approok-examples/src/main/resources/examples/oauth/crm-api.json) · [Access test](../../../approok-examples/src/test/java/com/approok/examples/oauth/OAuthCrmIntegrationTest.java) · [Run the CRM example](../../../approok-examples/README.md#protect-the-crm-api-with-oauth-client-credentials)

## What I hope lasts

Years after you ship, I'd like you to be able to say that your application still does its job, you can keep it up to date, and you understand how to change it. A developer joining your team should be able to find your conventions and show you how they checked their work. You still decide what ships.

The project README lists the build requirements and shows how to try the current source. [Build AppRook](../../../README.md#build-from-source)

## Run the example

Use JDK 25 and Maven to build the examples from the AppRook 0.1.0 source tree. [Build the examples and set the classpath](../user-guide/first-application.md#build-and-run)

Start with the local stock query. It prints `Items with fewer than five in stock = [pencils=3]`. Then try the distributed version, which starts three nodes in one JVM. Look for `Cache client queried pencils=3 and holds 0 local entries`. The reader got its answer from the node that owns the stock. [Run the local example](../../../approok-examples/README.md#query-and-update-a-local-cache) · [Run the distributed example](../../../approok-examples/README.md#query-a-distributed-cache) · [DistributedCacheExample.java](../../../approok-examples/src/main/java/com/approok/examples/cache/DistributedCacheExample.java)
