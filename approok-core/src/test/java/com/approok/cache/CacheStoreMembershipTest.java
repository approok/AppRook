package com.approok.cache;

import com.approok.core.async.AsyncResult;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.CacheMode;
import com.approok.core.type.NodeType;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CacheStoreMembershipTest {
    private static void describe(ClusterNode node, String name) {
        node.setName(name); node.setNodeType(NodeType.EventBusApp); node.setAttributes(Map.of());
    }

    @Test void startupSyncSendsDefinitionsButNeverQueuesSnapshotForANonStoreClient() {
        try (var primary = new ReplicationFixture()) {
            describe(primary.context, "fb-saas-cache-store");
            describe(primary.node("client", true), "fb-saas-auth");
            primary.cache.config.setCacheMode(CacheMode.PARTITIONED)
                    .setStoreGroup(CacheGroup.nodeName("fb-saas-cache-store"));
            primary.cache.putLocal("entries", "lookup-data");
            List<AsyncResult<CacheSyncHolder>> replies = new ArrayList<>();
            primary.caching.getCacheMessageHandler().syncRequest(new TCPMessage().setNodeId("client"), replies::add);
            primary.run();
            assertEquals(1, replies.size()); assertTrue(replies.getFirst().succeeded());
            assertEquals(1, replies.getFirst().result().getCacheInfo().size(), "Clients still need the cache definition for remote queries");
            assertTrue(primary.sent.isEmpty(), "Metadata-only clients must not receive CLEAR or PUT replication");
            assertTrue(primary.cache.getRemoteQueue().isEmpty());
        }
    }

    @Test void snapshotRejectsExplicitNonStoreTargetBeforeOutboxAdmission() {
        try (var primary = new ReplicationFixture()) {
            describe(primary.context, "store"); var client = primary.node("client", false); describe(client, "auth");
            primary.cache.config.setCacheMode(CacheMode.PARTITIONED).setStoreGroup(CacheGroup.nodeName("store"));
            List<AsyncResult<Void>> replies = new ArrayList<>();
            primary.cache.replaceSnapshotToRemote(client, replies::add); primary.run();
            assertEquals(1, replies.size()); assertTrue(replies.getFirst().failed());
            assertTrue(primary.cache.getRemoteQueue().isEmpty()); assertTrue(primary.sent.isEmpty());
        }
    }

    @Test void senderAndReceiverAgreeOnTheStoreGroupForEveryMode() {
        try (var fixture = new ReplicationFixture()) {
            var node = fixture.node("other", false); describe(node, "other-group"); describe(fixture.context, "cache-group");
            // Use production membership selection, not the replication fixture's simplified target list.
            Caching membership = new Caching(fixture.cluster);
            fixture.cache.config.setCacheGroup(CacheGroup.nodeName("cache-group")).setStoreGroup(CacheGroup.nodeName("other-group"));
            fixture.cache.config.setCacheMode(CacheMode.REPLICATED);
            assertTrue(membership.isStoreNode(fixture.cache));
            assertEquals(List.of(fixture.context), membership.getStoreNodes(fixture.cache, true));
            fixture.cache.config.setCacheMode(CacheMode.PARTITIONED);
            assertFalse(membership.isStoreNode(fixture.cache));
            assertEquals(List.of(node), membership.getStoreNodes(fixture.cache, true));
            fixture.cache.config.setStoreGroup(null);
            assertTrue(membership.isStoreNode(fixture.cache));
            assertEquals(2, membership.getStoreNodes(fixture.cache, true).size());
            fixture.cache.config.setCacheMode(CacheMode.LOCAL);
            assertEquals(List.of(fixture.context), membership.getStoreNodes(fixture.cache, true));
            assertTrue(membership.getStoreNodes(fixture.cache, false).isEmpty());
        }
    }
}
