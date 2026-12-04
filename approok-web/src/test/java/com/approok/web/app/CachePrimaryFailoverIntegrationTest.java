package com.approok.web.app;

import com.approok.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import java.util.List;
import static com.approok.web.app.ClusterProcessTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class CachePrimaryFailoverIntegrationTest {
    private JsonObject command(ClusterProcessTestSupport.Node node, String operation) throws Exception {
        return node.command(new JsonObject().put("op", operation).put("cache", "durable-failover"));
    }
    private JsonObject write(ClusterProcessTestSupport.Node node, String operation, String value, boolean remove) throws Exception {
        return node.command(new JsonObject().put("op", operation).put("cache", "durable-failover").put("value", value).put("remove", remove));
    }

    @Test void actualClusterElectsNewPrimaryAndRecoversFormerPrimaryDiskAfterRestart() throws Exception {
        try (var cluster = new ClusterProcessTestSupport()) {
            cluster.start("discovery", "discovery");
            var old = cluster.start("orders", "primary"); var next = cluster.start("orders", "backup");
            var replica = cluster.start("orders", "replica");
            command(old, "cacheCreate");
            await(() -> Boolean.TRUE.equals(command(replica, "cacheState").getBoolean("exists")), 15, "Cache definition was not replicated");
            command(replica, "cacheWatch");
            old.command(new JsonObject().put("op", "cachePause").put("cache", "durable-failover").put("target", "replica"));
            write(old, "cacheEnqueue", "first", false); write(old, "cacheEnqueue", null, true); write(old, "cacheEnqueue", "last", false);
            await(() -> "last".equals(command(next, "cacheState").getString("value"))
                    && command(old, "cacheState").getInteger("pending") == 3, 15, "Did not retain an ordered offline backlog");
            old.close();
            await(() -> {
                var state = command(next, "cacheState"); return state.getString("local").equals(state.getString("primary"));
            }, 20, "Cluster did not elect the next primary. Logs: " + cluster.output);
            assertFalse(command(next, "cacheState").getBoolean("ready"));
            assertTrue(write(next, "cachePut", "too-early", false).getBoolean("failed"));
            var restarted = cluster.start("orders", "primary");
            await(() -> Boolean.TRUE.equals(command(next, "cacheState").getBoolean("ready"))
                    && "last".equals(command(replica, "cacheState").getString("value"))
                    && command(restarted, "cacheState").getInteger("pending") == 0, 30,
                    "Outbox did not hand over after the former primary restarted. Logs: " + cluster.output);
            assertFalse(write(next, "cachePut", "new-owner", false).getBoolean("failed"));
            await(() -> "new-owner".equals(command(replica, "cacheState").getString("value")), 10, "New primary writes did not follow the backlog");
            assertEquals(List.of("first", "last", "new-owner"), command(replica, "cacheState").getJsonArray("events").getList());
            assertEquals(0, command(next, "cacheState").getInteger("pending"));
            for (var node : cluster.processes) assertFalse(java.nio.file.Files.readString(node.log).contains("LEAK:"), "Buffer leak: " + node.log);
        }
    }
}
