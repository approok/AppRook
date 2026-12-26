package com.approok.web.http.discoveryV2;

import com.approok.core.socket.tcp.TcpMemoryBudget;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class HttpJoinStatusOverloadTest {
    @Test
    void onlyTheVerifiedOwnerCanSeeOverload(@TempDir Path directory) throws Exception {
        long total = 16_384;
        var settings = new TcpMemoryBudget.Settings(TcpMemoryBudget.Mode.SIMPLE, total, 4096L, null, null, null);
        try (var cluster = new HttpJoinStatusOwnershipTest.Fixture(directory, config -> config.setTcpMemory(settings))) {
            cluster.joinBoth();
            cluster.assertOwners();
            var budget = cluster.app.tcpMemoryBudget();
            var channel = new EmbeddedChannel();
            try {
                int wait = 150;
                int requestBytes = HttpJoinStatusOwnershipTest.Fixture.request(cluster.queued.token, wait).length;
                // DiscoveryBodyLimit accounts for the last bytes while dispatching each equal-length body.
                try (var held = budget.begin(channel, true)) {
                    held.growTo(total - requestBytes);
                    assertFalse(budget.discoveryOverloaded());
                    var response = cluster.status(cluster.queued, cluster.queued.token, wait);
                    assertEquals(503, response.code());
                    assertEquals("OVERLOADED", response.json().getString("cause"));
                    cluster.assertHidden(cluster.active, cluster.queued, wait);
                    assertEquals(503, cluster.status(cluster.queued, cluster.queued.token, wait).code());
                }
                assertFalse(budget.discoveryOverloaded());
                cluster.assertOwners();
            } finally {
                channel.finishAndReleaseAll();
            }
        }
    }
}
