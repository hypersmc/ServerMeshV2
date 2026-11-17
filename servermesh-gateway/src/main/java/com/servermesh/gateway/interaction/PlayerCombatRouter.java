package com.servermesh.gateway.interaction;

import com.servermesh.common.player.PlayerDamageRequest;
import com.servermesh.common.player.PlayerDamageResponse;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.player.PlayerStateSyncManager;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Vec;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.network.packet.client.ClientPacket;
import net.minestom.server.network.packet.client.play.ClientInteractEntityPacket;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** Routes player-vs-player actions through the target player's authoritative shard. */
public final class PlayerCombatRouter implements AutoCloseable {
    private static final double PLAYER_ATTACK_REACH_BLOCKS = 7.0D;
    private static final Sound PLAYER_HURT_SOUND = Sound.sound(Key.key("minecraft:entity.player.hurt"), Sound.Source.PLAYER, 0.8F, 1.0F);

    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final AuthorityRouter authorityRouter;
    private final PlayerStateSyncManager playerStateSyncManager;
    private final ExecutorService executor = Executors.newFixedThreadPool(2, r -> {
        Thread thread = new Thread(r, "servermesh-player-combat");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicLong sequence = new AtomicLong();
    private final Map<UUID, Long> lastAcceptedAttackByAttacker = new ConcurrentHashMap<>();

    public PlayerCombatRouter(GatewayConfig config,
                       RegionDirectory directory,
                       MeshNodeClient shardClient,
                       ShardHealthMonitor healthMonitor,
                       AuthorityRouter authorityRouter,
                       PlayerStateSyncManager playerStateSyncManager) {
        this.config = Objects.requireNonNull(config, "config");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.authorityRouter = Objects.requireNonNull(authorityRouter, "authorityRouter");
        this.playerStateSyncManager = Objects.requireNonNull(playerStateSyncManager, "playerStateSyncManager");
    }

    public boolean denyPacketBecausePlayerFrozen(PlayerPacketEvent event, String reason) {
        ClientPacket packet = event.getPacket();
        if (!(packet instanceof ClientInteractEntityPacket interactPacket)) {
            return false;
        }
        Player target = playerByEntityId(interactPacket.targetId());
        if (target == null) {
            return false;
        }
        event.setCancelled(true);
        event.getPlayer().sendActionBar(Component.text(reason));
        return true;
    }

    public void handlePacket(PlayerPacketEvent event) {
        ClientPacket packet = event.getPacket();
        if (!(packet instanceof ClientInteractEntityPacket interactPacket)) {
            return;
        }
        Player attacker = event.getPlayer();
        Player target = playerByEntityId(interactPacket.targetId());
        if (target == null || target.getUuid().equals(attacker.getUuid())) {
            return;
        }

        // For this milestone, only attacks mutate player state. Right-click player
        // actions can be routed later when we add inventories/trading/custom UX.
        if (!(interactPacket.type() instanceof ClientInteractEntityPacket.Attack)) {
            return;
        }

        event.setCancelled(true);
        routeAttack(attacker, target);
    }

    private void routeAttack(Player attacker, Player target) {
        if (playerStateSyncManager.isKnownDead(attacker)) {
            attacker.sendActionBar(Component.text(playerStateSyncManager.deadReason(attacker)));
            return;
        }
        if (playerStateSyncManager.isKnownDead(target)) {
            attacker.sendActionBar(Component.text("Mesh player attack denied: target is already dead"));
            return;
        }
        if (attacker.getGameMode() == GameMode.SPECTATOR) {
            attacker.sendActionBar(Component.text("Mesh player attack denied: spectator mode"));
            return;
        }
        if (target.getGameMode() == GameMode.SPECTATOR || target.getGameMode() == GameMode.CREATIVE) {
            attacker.sendActionBar(Component.text("Mesh player attack denied: target is damage immune"));
            return;
        }
        if (authorityRouter.isPlayerFrozen(attacker)) {
            attacker.sendActionBar(Component.text(authorityRouter.frozenReason(attacker)));
            return;
        }
        if (!isWithinReach(attacker, target)) {
            attacker.sendActionBar(Component.text("Mesh player attack denied: too far away"));
            return;
        }
        long cooldownRemaining = attackCooldownRemaining(attacker.getUuid());
        if (cooldownRemaining > 0L) {
            attacker.sendActionBar(Component.text("Mesh attack cooldown: " + cooldownRemaining + "ms"));
            return;
        }

        String targetAuthorityShardId = authorityRouter.authorityShardId(target.getUuid());
        if (targetAuthorityShardId == null || targetAuthorityShardId.isBlank()) {
            attacker.sendActionBar(Component.text("Mesh player attack denied: target has no authority shard"));
            return;
        }
        if (healthMonitor.isUnavailable(targetAuthorityShardId)) {
            attacker.sendActionBar(Component.text("Mesh player attack denied: target shard "
                    + targetAuthorityShardId + " is " + healthMonitor.stateName(targetAuthorityShardId)));
            return;
        }
        Optional<ShardRoute> route = directory.byId(targetAuthorityShardId);
        if (route.isEmpty()) {
            attacker.sendActionBar(Component.text("Mesh player attack failed: missing shard route " + targetAuthorityShardId));
            return;
        }

        lastAcceptedAttackByAttacker.put(attacker.getUuid(), System.currentTimeMillis());
        long seq = sequence.incrementAndGet();
        PlayerDamageRequest request = new PlayerDamageRequest(
                attacker.getUuid(),
                target.getUuid(),
                seq,
                config.playerAttackDamage,
                attacker.getPosition().x(),
                attacker.getPosition().y(),
                attacker.getPosition().z(),
                "player-attack",
                config.playerKnockbackHorizontal,
                config.playerKnockbackVertical,
                config.playerDamageInvulnerabilityMillis
        );

        executor.submit(() -> {
            try {
                PlayerDamageResponse response = shardClient.damagePlayer(route.get(), request);
                if (!response.ok()) {
                    attacker.sendActionBar(Component.text("Mesh player attack rejected by "
                            + route.get().shardId() + ": " + response.message()));
                    return;
                }
                if (response.snapshot() != null) {
                    playerStateSyncManager.applyAuthoritativeState(target, response.snapshot(), "player-attack");
                }
                applyCombatFeedback(attacker, target, response);
                String hpText = response.snapshot() == null ? "?" : String.format("%.1f", response.snapshot().health());
                String extra = response.damaged()
                        ? " | hp=" + hpText
                        : " | blocked=" + response.invulnerabilityMillisRemaining() + "ms";
                attacker.sendActionBar(Component.text("Mesh player attack routed to "
                        + route.get().shardId() + extra));
            } catch (Exception e) {
                System.err.printf("[gateway] player attack route failed %s -> %s via %s: %s%n",
                        attacker.getUsername(), target.getUsername(), route.get().shardId(), e.getMessage());
                attacker.sendActionBar(Component.text("Mesh player attack failed: " + route.get().shardId()));
            }
        });
    }

    private void applyCombatFeedback(Player attacker, Player target, PlayerDamageResponse response) {
        if (!response.ok() || !response.damaged()) {
            return;
        }
        MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
            if (!target.isOnline()) {
                return;
            }
            target.triggerStatus((byte) 2);
            Vec knockback = new Vec(response.knockbackX(), response.knockbackY(), response.knockbackZ());
            if (knockback.lengthSquared() > 0.0001D && target.getHealth() > 0.0F) {
                target.setVelocity(knockback);
            }
            target.playSound(PLAYER_HURT_SOUND, target.getPosition());
            if (attacker.isOnline()) {
                attacker.playSound(PLAYER_HURT_SOUND, target.getPosition());
            }
        });
    }

    private Player playerByEntityId(int entityId) {
        for (Player player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            if (player.isOnline() && player.getEntityId() == entityId) {
                return player;
            }
        }
        return null;
    }

    private boolean isWithinReach(Player attacker, Player target) {
        double reach = PLAYER_ATTACK_REACH_BLOCKS;
        return attacker.getPosition().distanceSquared(target.getPosition()) <= reach * reach;
    }

    private long attackCooldownRemaining(UUID attackerId) {
        long now = System.currentTimeMillis();
        long cooldown = Math.max(0L, config.playerAttackCooldownMillis);
        lastAcceptedAttackByAttacker.entrySet().removeIf(entry -> now - entry.getValue() > cooldown * 4L + 1000L);
        Long previous = lastAcceptedAttackByAttacker.get(attackerId);
        if (previous == null || cooldown <= 0L) {
            return 0L;
        }
        long elapsed = now - previous;
        return elapsed >= cooldown ? 0L : cooldown - elapsed;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}