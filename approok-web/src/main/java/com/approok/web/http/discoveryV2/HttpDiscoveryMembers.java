package com.approok.web.http.discoveryV2;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;

import javax.net.ssl.SSLPeerUnverifiedException;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

/** Identity assignments received over authenticated coordinator channels. Owned by the discovery monitor. */
final class HttpDiscoveryMembers {
    record Member(String id, String uri, long generation) {
        JsonObject write(JsonObject entry) {
            return entry.put("memberUri", uri).put("memberGeneration", generation);
        }
    }

    private final String prefix;
    private final String localId;
    private final String localUri;
    private Member coordinator;
    private Map<String, Member> expected = new HashMap<>();
    private long lastGeneration;

    HttpDiscoveryMembers(String clusterId, String localId, String localUri) {
        this.prefix = "urn:approok:cluster:" + clusterId + ":member:";
        this.localId = localId;
        this.localUri = localUri;
    }

    private Member read(JsonObject entry) throws SSLPeerUnverifiedException {
        Object id = entry.getValue("id");
        Object uri = entry.getValue("memberUri");
        Object version = entry.getValue("memberGeneration");
        if (!(id instanceof String nodeId) || nodeId.isBlank() || nodeId.equals(localId)
                || !(uri instanceof String name) || name.equals(localUri) || !name.startsWith(prefix)
                || !(version instanceof Long || version instanceof Integer) || ((Number) version).longValue() < 1) {
            throw new SSLPeerUnverifiedException("Missing or invalid Discovery member binding");
        }
        String suffix = name.substring(prefix.length());
        try {
            if (!UUID.fromString(suffix).toString().equals(suffix)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) {
            throw new SSLPeerUnverifiedException("Invalid Discovery member URI");
        }
        return new Member(nodeId, name, ((Number) version).longValue());
    }

    void install(JsonArray list, String coordinatorId, String coordinatorUri) throws SSLPeerUnverifiedException {
        var bindings = new HashMap<String, Member>();
        var identities = new HashSet<String>();
        for (int i = 0; i < list.size(); i++) {
            Member member = read(list.getJsonObject(i));
            if (bindings.putIfAbsent(member.id(), member) != null || !identities.add(member.uri())) {
                throw new SSLPeerUnverifiedException("Duplicate member binding in Discovery list");
            }
        }
        var owner = bindings.get(coordinatorId);
        if (owner == null || !owner.uri().equals(coordinatorUri)
                || coordinator != null && (!coordinator.id().equals(owner.id()) || owner.generation() <= lastGeneration)) {
            throw new SSLPeerUnverifiedException("Stale or unexpected Discovery coordinator");
        }
        for (var member : bindings.values()) {
            if (member != owner && member.generation() >= owner.generation()) {
                throw new SSLPeerUnverifiedException("Invalid Discovery membership order");
            }
        }
        coordinator = owner;
        expected = bindings;
        lastGeneration = owner.generation();
    }

    Member prepare(JsonObject entry) throws SSLPeerUnverifiedException {
        Member member = read(entry);
        if (coordinator == null || member.generation() <= lastGeneration || expected.containsKey(member.id())
                || expected.values().stream().anyMatch(peer -> peer.uri().equals(member.uri()))) {
            throw new SSLPeerUnverifiedException("Stale or duplicate Discovery admission");
        }
        expected.put(member.id(), member);
        lastGeneration = member.generation();
        return member;
    }

    Member requireUpdate(JsonObject entry) throws SSLPeerUnverifiedException {
        Member member = read(entry);
        if (member.equals(coordinator) || !member.equals(expected.get(member.id()))) {
            throw new SSLPeerUnverifiedException("Unexpected Discovery membership update");
        }
        return member;
    }

    Member currentPeer(String id, String uri, boolean isCoordinator) throws SSLPeerUnverifiedException {
        Member member = expected.get(id);
        if (member == null || !member.uri().equals(uri) || isCoordinator != member.equals(coordinator)) {
            throw new SSLPeerUnverifiedException("Node TCP certificate does not match the announced member");
        }
        return member;
    }

    void requirePeer(String id, String uri, boolean isCoordinator) throws SSLPeerUnverifiedException {
        currentPeer(id, uri, isCoordinator);
    }

    Member coordinator() {
        return coordinator;
    }

	boolean unchangedSinceInstall(Member owner) {
		return owner != null && owner == coordinator && lastGeneration == owner.generation();
	}

    void remove(Member member) {
        expected.remove(member.id(), member);
    }

    void clear() {
        expected.clear();
        coordinator = null;
        lastGeneration = 0;
    }
}
