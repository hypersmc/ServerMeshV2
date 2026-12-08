package com.servermesh.gateway.player;

import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.backend.BackendPlayerSessionManager;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.timer.Task;
import net.minestom.server.timer.TaskSchedule;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** One presentation owner for mesh lifecycle titles. Never changes gameplay or readiness. */
public final class PlayerMeshStatus implements AutoCloseable {
    public record Status(String title, String subtitle, String shard, boolean immediate) {}
    private record Boundary(String shard, String health, long until) {}
    private static final long BOUNDARY_NOTICE_MILLIS = 1200L;
    private static final Title.Times PENDING_TIMES = Title.Times.times(
            Duration.ZERO, Duration.ofSeconds(3), Duration.ZERO);
    private static final Title.Times READY_TIMES = Title.Times.times(
            Duration.ZERO, Duration.ofMillis(1200), Duration.ofMillis(250));

    private final GatewayConfig config;
    private final PlayerSafeJoinManager safeJoin;
    private final AuthorityRouter authority;
    private final BackendPlayerSessionManager backend;
    private final ShardHealthMonitor health;
    private final PlayerStateSyncManager playerState;
    private final Map<Player, Entry> tracked = new ConcurrentHashMap<>();
    private Task task;

    private static final class Entry {
        final MeshStatusPresentation presentation = new MeshStatusPresentation();
        String lastReadyShard;
        volatile Boundary boundary;
    }

    public PlayerMeshStatus(GatewayConfig config, PlayerSafeJoinManager safeJoin,
                            AuthorityRouter authority, BackendPlayerSessionManager backend,
                            ShardHealthMonitor health, PlayerStateSyncManager playerState) {
        this.config = config;
        this.safeJoin = safeJoin;
        this.authority = authority;
        this.backend = backend;
        this.health = health;
        this.playerState = playerState;
    }

    public void start() {
        if (config.playerStatusTitlesEnabled && task == null) {
            task = MinecraftServer.getSchedulerManager().buildTask(this::tick)
                    .repeat(TaskSchedule.tick(5)).schedule();
        }
    }

    /** Track only after the first play-state spawn. */
    public void track(Player player) {
        if (config.playerStatusTitlesEnabled && player != null) tracked.putIfAbsent(player, new Entry());
    }

    public void untrack(Player player) {
        if (player != null) tracked.remove(player);
    }

    public void blocked(Player player, String shard, String healthState) {
        Entry entry = tracked.get(player);
        if (entry != null) entry.boundary = new Boundary(shard, healthState, now() + BOUNDARY_NOTICE_MILLIS);
    }

    private static long now() { return System.nanoTime() / 1_000_000L; }

    private void tick() {
        long now = now();
        for (var item : tracked.entrySet()) {
            Player player = item.getKey();
            Entry entry = item.getValue();
            if (!player.isOnline()) {
                tracked.remove(player, entry);
                continue;
            }
            try {
                update(player, entry, now);
            } catch (Exception e) {
                System.err.printf("[gateway] mesh status display failed player=%s: %s%n",
                        player.getUsername(), e.getMessage());
            }
        }
    }

    private void update(Player player, Entry entry, long now) {
        Status status = null;
        String shard = authority.authorityShardId(player.getUuid());
        boolean dead = playerState.isKnownDead(player);
        boolean ready = false;
        if (!dead) {
            status = safeJoin.titleStatus(player);
            if (status == null && shard != null) {
                if (config.freezePlayersWhenAuthorityShardUnavailable && !health.isOnline(shard)) {
                    status = new Status("Reconnecting", shard + " is " + health.stateName(shard), shard, true);
                } else if (backend.requiresReadyBackend(player.getUuid(), shard)) {
                    String title = entry.lastReadyShard == null ? "Connecting"
                            : shard.equals(entry.lastReadyShard) ? "Reconnecting" : "Switching server";
                    status = new Status(title, "Connecting to " + shard, shard, false);
                } else if (health.isOnline(shard)) {
                    ready = true;
                    entry.lastReadyShard = shard;
                }
            }
        }

        // A blocked border is a lower-priority, short-lived notice. It must not
        // overwrite an active recovery title or display a false reconnect success.
        Boundary boundary = entry.boundary;
        boolean boundaryOnly = false;
        if (status == null && !dead && boundary != null && now < boundary.until()
                && health.isUnavailable(boundary.shard())) {
            status = new Status("Server unavailable", boundary.shard() + " is " + boundary.health(),
                    boundary.shard(), true);
            boundaryOnly = true;
        }

        MeshStatusPresentation.Decision decision = entry.presentation.update(
                status, boundaryOnly, ready && !dead, now);
        switch (decision) {
            case SHOW -> player.showTitle(Title.title(
                    Component.text(status.title(), NamedTextColor.GOLD),
                    Component.text(status.subtitle(), NamedTextColor.GRAY), PENDING_TIMES));
            case READY -> player.showTitle(Title.title(
                    Component.text("Connected", NamedTextColor.GREEN),
                    Component.text(shard == null ? "" : shard, NamedTextColor.GRAY), READY_TIMES));
            case CLEAR -> player.clearTitle();
            case NONE -> { }
        }
    }

    @Override public void close() {
        if (task != null) task.cancel();
        tracked.clear();
    }
}
