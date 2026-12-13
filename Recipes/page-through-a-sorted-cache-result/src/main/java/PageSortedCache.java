import com.approok.cache.query.eval.CacheQueryEvaluator;
import com.approok.cache.query.eval.ResultEntry;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.expr.Q;
import com.approok.cache.query.model.SortDir;
import com.approok.core.json.JsonObject;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class PageSortedCache {
    public static void main(String[] args) {
        Map<Object, JsonObject> rows = new LinkedHashMap<>();
        rows.put(103, new JsonObject().put("rank", 30));
        rows.put(104, new JsonObject().put("rank", 10));
        rows.put(101, new JsonObject().put("rank", 40));
        rows.put(102, new JsonObject().put("rank", 20));

        var evaluator = CacheQueryEvaluator.<JsonObject>newInstance();
        checkPage(rows, evaluator, 0, List.of(104, 102));
        checkPage(rows, evaluator, 2, List.of(103, 101));
        checkPage(rows, evaluator, 6, List.of());
    }

    private static void checkPage(Map<Object, JsonObject> rows, CacheQueryEvaluator<JsonObject> evaluator,
                                  int offset, List<Integer> expectedIds) {
        CacheQuery page = CacheQuery.all()
                .orderBy(Q.orderBy("rank", SortDir.ASC))
                .offset(offset)
                .limit(2);

        var ids = evaluator.evaluate(rows, page).getEntries().stream()
                .map(ResultEntry::getKey)
                .toList();
        if (!ids.equals(expectedIds)) {
            throw new AssertionError("Offset " + offset + ": expected " + expectedIds + ", got " + ids);
        }
        System.out.println("offset=" + offset + " ids=" + ids);
    }
}
