package com.servermesh.gateway.player;

import com.servermesh.common.player.PlayerDamageRequest;
import com.servermesh.common.player.PlayerDamageResponse;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.Block.Getter.Condition;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** Routes vanilla-style fall damage through the player's authoritative Paper shard. */
public final class PlayerFallDamageRouter implements AutoCloseable {
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final AuthorityRouter authorityRouter;
    private final PlayerStateSyncManager playerStateSyncManager;
    private final InstanceContainer instance;
    private final Map<UUID, FallState> fallStates = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong(50_000L);
    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "servermesh-fall-damage");
        thread.setDaemon(true);
        return thread;
    });

    public PlayerFallDamageRouter(GatewayConfig config,
                                  RegionDirectory directory,
                                  MeshNodeClient shardClient,
                                  ShardHealthMonitor healthMonitor,
                                  AuthorityRouter authorityRouter,
                                  PlayerStateSyncManager playerStateSyncManager,
                                  InstanceContainer instance) {
        this.config = Objects.requireNonNull(config, "config");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.authorityRouter = Objects.requireNonNull(authorityRouter, "authorityRouter");
        this.playerStateSyncManager = Objects.requireNonNull(playerStateSyncManager, "playerStateSyncManager");
        this.instance = Objects.requireNonNull(instance, "instance");
    }

    public void handleMove(Player player, Pos next, boolean onGround) {
        if (!config.playerFallDamageEnabled || player == null || next == null || !player.isOnline()) {
            return;
        }
        if (!takesFallDamage(player) || playerStateSyncManager.isKnownDead(player)) {
            reset(player.getUuid(), next.y());
            return;
        }
        if (isFallResetBlock(next)) {
            reset(player.getUuid(), next.y());
            return;
        }

        UUID playerId = player.getUuid();
        FallState previous = fallStates.get(playerId);
        if (onGround) {
            if (previous != null && !previous.onGround) {
                double distance = Math.max(0.0D, previous.highestY - next.y());
                double damage = vanillaFallDamage(distance, next);
                fallStates.put(playerId, new FallState(true, next.y()));
                if (damage > 0.0D) {
                    routeFallDamage(player, damage, distance);
                }
                return;
            }
            fallStates.put(playerId, new FallState(true, next.y()));
            return;
        }

        double highestY = previous == null ? next.y() : Math.max(previous.highestY, next.y());
        fallStates.put(playerId, new FallState(false, highestY));
    }

    public void playerLeft(Player player) {
        if (player != null) {
            fallStates.remove(player.getUuid());
        }
    }

    private boolean takesFallDamage(Player player) {
        GameMode mode = player.getGameMode();
        return mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE;
    }

    private double vanillaFallDamage(double fallDistance, Pos landingPosition) {
        double minimum = Math.max(0.0D, config.playerFallDamageSafeDistanceBlocks);
        if (fallDistance <= minimum) {
            return 0.0D;
        }
        double damage = Math.ceil(fallDistance - minimum);
        Block below = blockAt(landingPosition.blockX(), landingPosition.blockY() - 1, landingPosition.blockZ());
        String belowKey = key(below);
        if (belowKey.equals("minecraft:hay_block")) {
            damage *= 0.2D;
        } else if (belowKey.equals("minecraft:slime_block") || belowKey.endsWith("_bed")) {
            damage = 0.0D;
        }
        return Math.max(0.0D, damage);
    }

    private boolean isFallResetBlock(Pos position) {
        String feet = key(blockAt(position.blockX(), position.blockY(), position.blockZ()));
        String head = key(blockAt(position.blockX(), position.blockY() + 1, position.blockZ()));
        String below = key(blockAt(position.blockX(), position.blockY() - 1, position.blockZ()));
        return isFallResetKey(feet) || isFallResetKey(head) || isFallResetKey(below);
    }

    private boolean isFallResetKey(String key) {
        return key.equals("minecraft:water")
                || key.equals("minecraft:lava")
                || key.equals("minecraft:ladder")
                || key.equals("minecraft:vine")
                || key.equals("minecraft:weeping_vines")
                || key.equals("minecraft:twisting_vines")
                || key.equals("minecraft:cobweb")
                || key.equals("minecraft:scaffolding")
                || key.equals("minecraft:powder_snow")
                || key.equals("minecraft:sweet_berry_bush");
    }

    private void routeFallDamage(Player player, double damage, double fallDistance) {
        String authorityShardId = authorityRouter.authorityShardId(player.getUuid());
        if (authorityShardId == null || authorityShardId.isBlank()) {
            player.sendActionBar(Component.text("ServerMesh fall damage skipped: no authority shard"));
            return;
        }
        if (!healthMonitor.isOnline(authorityShardId)) {
            player.sendActionBar(Component.text("ServerMesh fall damage skipped: authority shard "
                    + authorityShardId + " is " + healthMonitor.stateName(authorityShardId)));
            return;
        }
        Optional<ShardRoute> route = directory.byId(authorityShardId);
        if (route.isEmpty()) {
            player.sendActionBar(Component.text("ServerMesh fall damage skipped: missing shard route " + authorityShardId));
            return;
        }

        Pos pos = player.getPosition();
        PlayerDamageRequest request = new PlayerDamageRequest(
                null,
                player.getUuid(),
                sequence.incrementAndGet(),
                damage,
                pos.x(),
                pos.y(),
                pos.z(),
                "fall",
                0.0D,
                0.0D,
                0L
        );
        executor.submit(() -> {
            try {
                PlayerDamageResponse response = shardClient.damagePlayer(route.get(), request);
                if (!response.ok()) {
                    MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                        if (player.isOnline()) {
                            player.sendActionBar(Component.text("ServerMesh fall damage rejected: " + response.message()));
                        }
                    });
                    return;
                }
                if (response.snapshot() != null) {
                    playerStateSyncManager.applyAuthoritativeState(player, response.snapshot(),
                            "fall-distance=" + String.format(Locale.ROOT, "%.2f", fallDistance));
                }
            } catch (Exception e) {
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                    if (player.isOnline()) {
                        player.sendActionBar(Component.text("ServerMesh fall damage failed: " + route.get().shardId()));
                    }
                });
                System.err.printf("[gateway] fall damage route failed for %s via %s: %s%n",
                        player.getUsername(), route.get().shardId(), e.getMessage());
            }
        });
    }

    private void reset(UUID playerId, double y) {
        if (playerId != null) {
            fallStates.put(playerId, new FallState(true, y));
        }
    }

    private Block blockAt(int x, int y, int z) {
        try {
            return instance.getBlock(x, y, z, Condition.NONE);
        } catch (Throwable ignored) {
            return Block.AIR;
        }
    }

    private static String key(Block block) {
        if (block == null || block.isAir() || block.key() == null) return "minecraft:air";
        return block.key().asString().toLowerCase(Locale.ROOT);
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }

    private record FallState(boolean onGround, double highestY) {}
}
