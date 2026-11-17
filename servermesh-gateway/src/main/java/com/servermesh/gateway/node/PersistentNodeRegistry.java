package com.servermesh.gateway.node;

import com.servermesh.common.node.MeshNodeStatus;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class PersistentNodeRegistry {
    private record Entry(MeshNodeStatus status, long receivedAtMillis, boolean connected) {}

    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public void update(MeshNodeStatus status) {
        if (status == null || status.shardId() == null || status.shardId().isBlank()) return;
        entries.put(status.shardId(), new Entry(status, System.currentTimeMillis(), true));
    }

    public void markDisconnected(String shardId) {
        entries.computeIfPresent(shardId, (id, old) -> new Entry(old.status(), old.receivedAtMillis(), false));
    }

    public Optional<MeshNodeStatus> status(String shardId) {
        Entry entry = entries.get(shardId);
        return entry == null ? Optional.empty() : Optional.of(entry.status());
    }

    public boolean hasStatus(String shardId) {
        return entries.containsKey(shardId);
    }

    public boolean isFresh(String shardId, long timeoutMillis) {
        Entry entry = entries.get(shardId);
        if (entry == null || !entry.connected()) return false;
        return System.currentTimeMillis() - entry.receivedAtMillis() <= Math.max(250L, timeoutMillis);
    }

    public String debugState(String shardId) {
        Entry entry = entries.get(shardId);
        if (entry == null) return "no persistent status";
        long age = System.currentTimeMillis() - entry.receivedAtMillis();
        return "connected=" + entry.connected() + " ageMs=" + age + " backend=" + entry.status().backend();
    }
}