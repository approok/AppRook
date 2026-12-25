package com.approok.web.http.discoveryV2;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import javax.net.ssl.SSLPeerUnverifiedException;

import org.junit.jupiter.api.Test;

import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.type.NodeType;

class HttpDiscoveryMembersTest {
    private final String cluster = UUID.randomUUID().toString();
    private final String prefix = "urn:approok:cluster:" + cluster + ":member:";
    private final String owner = prefix + UUID.randomUUID();
    private final String self = prefix + UUID.randomUUID();
    private final String other = prefix + UUID.randomUUID();
    private final HttpDiscoveryMembers members = new HttpDiscoveryMembers(cluster, "self", self);

    private JsonObject entry(String id, String uri, long generation) {
        return new HttpDiscoveryMembers.Member(id, uri, generation).write(new JsonObject()
                .put("id", id).put("nodeType", NodeType.EventBusApp.name()).put("joinTime", 1L)
                .put("attributes", new JsonObject()).put("addresses", new JsonArray()));
    }

    private JsonArray initial() { return new JsonArray().add(entry("owner", owner, 3)); }

    @Test void onlyAuthenticatedCoordinatorCanAdvertiseTheJoinWindow() {
        var list = initial().add(entry("peer", other, 2));
        var coordinator = list.getJsonObject(0);
        assertEquals(60_000, HttpDiscoveryMesh.confirmationTimeoutMillis(list, "owner", 1000));
        assertEquals(80_000, HttpDiscoveryMesh.confirmationTimeoutMillis(list, "owner", 80_000));
        coordinator.put("joinTimeoutMillis", 75_000L);
        assertEquals(75_000, HttpDiscoveryMesh.confirmationTimeoutMillis(list, "owner", 1000));
        assertEquals("owner", ClusterNode.fromJson(new JsonObject(coordinator.encode())).id());
        coordinator.put("joinTimeoutMillis", 120_000);
        assertEquals(120_000, HttpDiscoveryMesh.confirmationTimeoutMillis(list, "owner", 1000));
        list.getJsonObject(1).put("joinTimeoutMillis", 75_000);
        assertThrows(IllegalArgumentException.class,
                () -> HttpDiscoveryMesh.confirmationTimeoutMillis(list, "owner", 1000));
    }

    @Test void malformedOrUnboundedJoinWindowsAreRejectedBeforeOpeningSockets() {
        var list = initial();
        var coordinator = list.getJsonObject(0);
        for (Object invalid : new Object[] { null, false, "75000", 1.5, 0, -1L, 120_001, Long.MAX_VALUE }) {
            coordinator.put("joinTimeoutMillis", invalid);
            assertThrows(IllegalArgumentException.class,
                    () -> HttpDiscoveryMesh.confirmationTimeoutMillis(list, "owner", 1000));
        }
        coordinator.put("joinTimeoutMillis", 150_000);
        assertEquals(150_000, HttpDiscoveryMesh.confirmationTimeoutMillis(list, "owner", 150_000));
    }

    @Test void oldReaderIgnoresAddedFieldsAndAuthenticatedReaderRejectsOldList() throws Exception {
        var row = entry("peer", other, 2);
        assertEquals("peer", ClusterNode.fromJson(new JsonObject(row.toString())).id());
        row.toMap().remove("memberUri");
        row.toMap().remove("memberGeneration");
        assertEquals("peer", ClusterNode.fromJson(row).id());
        assertThrows(SSLPeerUnverifiedException.class, () -> members.install(initial().add(row), "owner", owner));
        assertThrows(SSLPeerUnverifiedException.class, () -> members.requirePeer("owner", owner, true));
        assertThrows(SSLPeerUnverifiedException.class, () -> members.prepare(row));
    }

    @Test void unknownDuplicateForeignAndSelfIdentitiesDoNotReplaceTheLastValidList() throws Exception {
        members.install(initial().add(entry("peer", other, 1)), "owner", owner);
        for (var invalid : new JsonObject[] {entry("owner", other, 2), entry("duplicate", owner, 2),
                entry("self", other, 1), entry("alias", self, 1), entry("foreign", other.replace(cluster,
                        UUID.randomUUID().toString()), 1), entry("bad", prefix + "invalid", 1),
                entry("peer", other, 0), entry("peer", other, 5)}) {
            var update = new JsonArray().add(entry("owner", owner, 4)).add(invalid);
            assertThrows(SSLPeerUnverifiedException.class, () -> members.install(update, "owner", owner));
        }
        members.requirePeer("peer", other, false);
        assertThrows(SSLPeerUnverifiedException.class, () -> members.requirePeer("unknown", other, false));
        assertThrows(SSLPeerUnverifiedException.class, () -> members.requirePeer("owner", other, true));
        assertThrows(SSLPeerUnverifiedException.class, () -> members.requirePeer("peer", other, true));
        assertThrows(SSLPeerUnverifiedException.class, () -> members.requirePeer("peer", owner, false));
        assertThrows(SSLPeerUnverifiedException.class, () -> members.install(initial(), "owner", owner));
    }

    @Test void delayedLeaveOrJoinCannotRestoreAnExpiredAdmissionOrRemoveItsReplacement() throws Exception {
        var join = entry("peer", other, 4);
        assertThrows(SSLPeerUnverifiedException.class, () -> members.prepare(join));
        members.install(initial(), "owner", owner);
        assertThrows(SSLPeerUnverifiedException.class, () -> members.requireUpdate(join));
        var first = members.prepare(join);
        assertThrows(SSLPeerUnverifiedException.class, () -> members.prepare(join));
        assertThrows(SSLPeerUnverifiedException.class, () -> members.prepare(entry("alias", other, 5)));
        assertThrows(SSLPeerUnverifiedException.class, () -> members.prepare(entry("peer", prefix + UUID.randomUUID(), 5)));
        members.remove(members.requireUpdate(join));
        assertThrows(SSLPeerUnverifiedException.class, () -> members.requirePeer("peer", other, false));
        assertThrows(SSLPeerUnverifiedException.class, () -> members.prepare(join));
        members.prepare(entry("peer", other, 5));
        assertThrows(SSLPeerUnverifiedException.class, () -> members.requireUpdate(join));
        members.remove(first);
        members.requirePeer("peer", other, false);
        members.clear();
        assertThrows(SSLPeerUnverifiedException.class, () -> members.requirePeer("peer", other, false));
    }
}
