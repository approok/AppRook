# Page through a sorted cache result

*By the AppRook team.*

We read two IDs per page from four local cache rows. Each row had a distinct numeric `rank`. Here’s what the evaluator returned in ascending rank order.

```text
offset=0 ids=[104, 102]
offset=2 ids=[103, 101]
offset=6 ids=[]
```

The IDs are the map keys. We inserted 103 (rank 30), 104 (rank 10), 101 (rank 40), and 102 (rank 20). The first page contains the rows ranked 10 and 20. The second contains the rows ranked 30 and 40.

Use the same sort field and page size for each query. Pass the number of sorted rows to skip as the offset.

```java
CacheQuery page = CacheQuery.all()
        .orderBy(Q.orderBy("rank", SortDir.ASC))
        .offset(offset)
        .limit(2);

var ids = evaluator.evaluate(rows, page).getEntries().stream()
        .map(ResultEntry::getKey)
        .toList();
```

With `offset(2)`, the evaluator skips the first two rows. With `offset(6)`, it returns an empty page. All three queries here read the same four rows in memory. [Sorting and slicing in Core 0.1.0](https://github.com/approok/AppRook/blob/v0.1.0/approok-core/src/main/java/com/approok/cache/query/eval/CacheQueryEvaluator.java#L144-L160)

## Run it

From this directory, run these commands with JDK 21 and Maven 3.10.0. The first command installs AppRook Core 1.0.0-SNAPSHOT in your local Maven repository. The example checks the exact sequence of IDs on each page. [Runnable Java example](src/main/java/PageSortedCache.java)

```sh
mvn -f ../../pom.xml -pl approok-core -am install -DskipTests
mvn -q compile exec:java
```
