# Two espresso requests, one menu read

*By the AppRook team.*

Two customers ask for the price of an espresso, one after the other. Our menu lists it at 250 cents. Starting with an empty local cache, here's what the same Java method returns on each call.

```text
First request (cache miss) = 250 cents, menu reads = 1
Second request (cache hit) = 250 cents, menu reads = 1
```

`menu reads` counts calls to `menu.readPrice` across both requests. The first call reads the menu and waits for the cache write to finish. On the second call, `prices.get("espresso")` returns 250, so the method returns before it reaches the menu. **After two requests, the total is still one menu read.**

```java
private static int priceFor(String drink, Cache<Integer> prices, Menu menu) throws Exception {
    Integer cached = prices.get(drink);
    if (cached != null) {
        return cached;
    }

    int cents = menu.readPrice(drink);
    MenuPriceCache.<Integer>awaitResult(prices.put(drink, cents)::onComplete);
    return cents;
}
```

Run these commands from this directory with JDK 21 and Maven 3.10.0 in PowerShell or a POSIX shell. The launcher checks the price and read count after each call in the same JVM. [Full Java example](src/main/java/MenuPriceCache.java) · [Maven project](pom.xml)

```sh
mvn -f ../../pom.xml -pl approok-core -am install -DskipTests
mvn package dependency:copy-dependencies "-DincludeScope=runtime" "-DoutputDirectory=target"
java -cp "target/*" MenuPriceCache
```

The first command installs the checkout's AppRook Core 1.0.0-SNAPSHOT in your local Maven repository. The AppRook Core 0.1.0 release example shows how to create the same kind of local cache and wait for a write before reading it. [AppRook Core on Maven Central](https://repo.maven.apache.org/maven2/com/approok/approok-core/0.1.0/) · [Local cache example at v0.1.0](https://github.com/approok/AppRook/blob/v0.1.0/approok-examples/src/main/java/com/approok/examples/cache/LocalCacheExample.java)
