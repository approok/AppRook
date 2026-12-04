package com.approok.cache;

import com.approok.cache.query.expr.CacheQuery;
import java.nio.file.Path;

/** Process exits while the handoff protocol still owns live sockets, callbacks and WALs. */
public final class HandoffCrashProcess {
    public static void main(String[] args) {
        FailoverHarness mesh = new FailoverHarness(Path.of(args[1]));
        var old = mesh.add("primary"); mesh.add("backup"); mesh.add("replica");
        if (args[0].equals("chain")) mesh.add("third");
        mesh.offline("replica");
        if (args[0].equals("self-import")) mesh.offline("backup");
        old.cache.put("k", "first"); old.cache.remove(CacheQuery.all()); old.cache.put("k", "last"); mesh.drain();
        if (args[0].equals("self-import")) {
            mesh.nodes.get("backup").cache.addEntryUpdateListeners((event, key, before, after) -> Runtime.getRuntime().halt(44));
            mesh.promote("backup"); mesh.online("backup"); mesh.drain();
        } else if (args[0].equals("chain")) {
            mesh.offline("primary"); mesh.promote("backup", "primary"); mesh.drain();
            mesh.promote("third", "primary"); mesh.drain();
            mesh.before = delivery -> {
                if (delivery.target() == old && delivery.sent().message().getValue() instanceof CachePrimaryHandoff.Request request
                        && request.source() != null && request.commit() == null) Runtime.getRuntime().halt(43);
            };
            mesh.online("primary"); mesh.drain();
        } else {
            if (args[0].equals("import")) mesh.before = delivery -> {
                if (delivery.sent().message().getValue() instanceof CachePrimaryHandoff.Request request && request.commit() != null)
                    Runtime.getRuntime().halt(41);
            };
            else mesh.drop = delivery -> {
                if (delivery.sent().message().getValue() instanceof CachePrimaryHandoff.Request request && request.commit() != null)
                    Runtime.getRuntime().halt(42);
                return false;
            };
            mesh.promote("backup"); mesh.drain();
        }
        throw new AssertionError("Handoff did not reach the expected crash boundary");
    }
}
