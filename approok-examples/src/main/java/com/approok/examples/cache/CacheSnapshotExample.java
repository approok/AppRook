package com.approok.examples.cache;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;

import com.approok.cache.CacheSnapshots;
import com.approok.cache.query.aggregate.AggregateLimits;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.snapshot.ReadySnapshot;
import com.approok.cache.snapshot.SnapshotCount;
import com.approok.cache.snapshot.SnapshotException;
import com.approok.cache.snapshot.SnapshotPolicy;
import com.approok.cache.snapshot.SnapshotRow;
import com.approok.core.app.EventBusApplication;
import com.approok.examples.support.ExampleSupport;

/** Publishes two immutable generations of a roster and counts distinct people in each READY view. */
public final class CacheSnapshotExample {

    private CacheSnapshotExample() {
    }

    /**
     * Publishes complete batches, verifies row and distinct counts, and checks that
     * reloading the scope rejects a read against the superseded snapshot.
     *
     * @param args unused command-line arguments
     * @throws Exception if deployment, publication, aggregation or cleanup fails
     */
    public static void main(String[] args) throws Exception {
        var config = ExampleSupport.runtimeConfig();
        config.setCacheSnapshotPolicy(new SnapshotPolicy().setEnabled(true));
        var app = new EventBusApplication("cache-snapshot-example", config);
        try {
            ExampleSupport.deploy(app);
            try (var snapshots = app.caching().snapshots()) {
                publishRoster(app, snapshots);
            }
        } finally {
            ExampleSupport.shutdown(app);
        }
    }

    private static void publishRoster(EventBusApplication app, CacheSnapshots snapshots) throws Exception {
        String scope = "demo/employment-roster";
        var ticket = ExampleSupport.await(snapshots.begin(scope, app.id(), null, UUID.randomUUID().toString()));
        try {
            // Each employment has its own key. Two employments belong to the same person.
            var source = new ArrayList<>(List.of(row("employment-1", "P1"), row("employment-2", "P1"),
                    row("employment-3", "P2")));
            var first = ExampleSupport.await(snapshots.publish(ticket, source));
            source.clear();
            long rows = count(snapshots, first, CacheQuery.all().count());
            long people = count(snapshots, first, CacheQuery.all().countDistinct("personId"));
            if (rows != 3 || people != 2) {
                throw new IllegalStateException("Expected three employments and two distinct people");
            }
            System.out.printf("First READY snapshot: %d rows and %d distinct people%n", rows, people);

            ticket = ExampleSupport.await(snapshots.begin(scope, app.id(), ticket, UUID.randomUUID().toString()));
            var replacement = ExampleSupport.await(snapshots.publish(ticket, List.of(row("employment-4", "P3"))));
            requireStale(snapshots, first);
            if (count(snapshots, replacement, CacheQuery.all().countDistinct("personId")) != 1) {
                throw new IllegalStateException("Expected one distinct person in the replacement");
            }
            System.out.println("Stale snapshot rejected; replacement contains one distinct person");
        } finally {
            ExampleSupport.await(snapshots.invalidate(ticket));
        }
    }

    private static SnapshotRow row(String key, String personId) {
        return new SnapshotRow(key, Map.of("personId", personId));
    }

    private static long count(CacheSnapshots snapshots, ReadySnapshot ready, CacheQuery query) throws Exception {
        return ExampleSupport.<SnapshotCount>await(reply -> snapshots.aggregate(ready, query, new AggregateLimits(), reply))
                .value();
    }

    private static void requireStale(CacheSnapshots snapshots, ReadySnapshot previous) throws Exception {
        try {
            count(snapshots, previous, CacheQuery.all().count());
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof SnapshotException snapshot
                    && snapshot.getCode() == SnapshotException.Code.STALE) {
                return;
            }
            throw failure;
        }
        throw new IllegalStateException("A superseded snapshot must reject counts");
    }
}
