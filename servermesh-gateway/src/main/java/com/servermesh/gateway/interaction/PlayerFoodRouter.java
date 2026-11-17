package com.servermesh.gateway.interaction;

import com.servermesh.common.player.PlayerFoodRequest;
import com.servermesh.common.player.PlayerFoodResponse;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.player.PlayerStateSyncManager;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.component.DataComponents;
import net.minestom.server.entity.EquipmentSlot;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.entity.PlayerHand;
import net.minestom.server.event.item.PlayerFinishItemUseEvent;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.component.Food;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** Applies completed food use through the player's authoritative Paper shard. */
public final class PlayerFoodRouter implements AutoCloseable {
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final AuthorityRouter authorityRouter;
    private final PlayerStateSyncManager playerStateSyncManager;
    private final AtomicLong sequence = new AtomicLong();
    private final Map<UUID, Boolean> inFlight = new ConcurrentHashMap<>();
    private final ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "servermesh-player-food");
        thread.setDaemon(true);
        return thread;
    });

    public PlayerFoodRouter(RegionDirectory directory,
                            MeshNodeClient shardClient,
                            ShardHealthMonitor healthMonitor,
                            AuthorityRouter authorityRouter,
                            PlayerStateSyncManager playerStateSyncManager) {
        this.directory = Objects.requireNonNull(directory, "directory");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.authorityRouter = Objects.requireNonNull(authorityRouter, "authorityRouter");
        this.playerStateSyncManager = Objects.requireNonNull(playerStateSyncManager, "playerStateSyncManager");
    }

    public void handleFinish(PlayerFinishItemUseEvent event) {
        Player player = event.getPlayer();
        ItemStack used = event.getItemStack();
        if (player == null || used == null || used.isAir()) {
            return;
        }
        Food food = used.get(DataComponents.FOOD);
        if (food == null) {
            return;
        }
        if (player.getGameMode() == GameMode.CREATIVE || player.getGameMode() == GameMode.SPECTATOR) {
            return;
        }
        if (inFlight.putIfAbsent(player.getUuid(), Boolean.TRUE) != null) {
            player.getInventory().update(player);
            return;
        }

        String authorityShardId = authorityRouter.authorityShardId(player.getUuid());
        if (authorityShardId == null || authorityShardId.isBlank()) {
            inFlight.remove(player.getUuid());
            player.getInventory().update(player);
            player.sendActionBar(Component.text("ServerMesh food use failed: no authority shard"));
            return;
        }
        if (healthMonitor.isUnavailable(authorityShardId)) {
            inFlight.remove(player.getUuid());
            player.getInventory().update(player);
            player.sendActionBar(Component.text("ServerMesh food use denied: authority shard "
                    + authorityShardId + " is " + healthMonitor.stateName(authorityShardId)));
            return;
        }
        Optional<ShardRoute> route = directory.byId(authorityShardId);
        if (route.isEmpty()) {
            inFlight.remove(player.getUuid());
            player.getInventory().update(player);
            return;
        }

        PlayerFoodRequest request = new PlayerFoodRequest(
                player.getUuid(),
                sequence.incrementAndGet(),
                food.nutrition(),
                food.saturationModifier(),
                food.canAlwaysEat(),
                used.material().key().asString()
        );
        PlayerHand hand = event.getHand();
        executor.submit(() -> {
            try {
                PlayerFoodResponse response = shardClient.consumeFood(route.get(), request);
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                    inFlight.remove(player.getUuid());
                    if (!player.isOnline()) {
                        return;
                    }
                    if (!response.ok()) {
                        player.getInventory().update(player);
                        player.sendActionBar(Component.text("ServerMesh food rejected by " + route.get().shardId()
                                + ": " + response.message()));
                        return;
                    }
                    if (response.consumeItem()) {
                        consumeOne(player, hand, used);
                    } else {
                        player.getInventory().update(player);
                    }
                    if (response.snapshot() != null) {
                        playerStateSyncManager.applyAuthoritativeState(player, response.snapshot(), "food-consumed");
                    }
                    player.sendActionBar(Component.text(response.message()));
                });
            } catch (Exception e) {
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> {
                    inFlight.remove(player.getUuid());
                    if (player.isOnline()) {
                        player.getInventory().update(player);
                        player.sendActionBar(Component.text("ServerMesh food route failed: " + e.getMessage()));
                    }
                });
            }
        });
    }

    private static void consumeOne(Player player, PlayerHand hand, ItemStack expected) {
        EquipmentSlot slot = hand == PlayerHand.OFF ? EquipmentSlot.OFF_HAND : EquipmentSlot.MAIN_HAND;
        ItemStack current = player.getEquipment(slot);
        if (current == null || current.isAir() || !current.isSimilar(expected)) {
            player.getInventory().update(player);
            return;
        }
        ItemStack remainder = current.get(DataComponents.USE_REMAINDER);
        if (remainder != null && !remainder.isAir()) {
            if (current.amount() <= 1) {
                player.setEquipment(slot, remainder);
            } else {
                player.setEquipment(slot, current.consume(1));
                player.getInventory().addItemStack(remainder);
            }
        } else {
            player.setEquipment(slot, current.consume(1));
        }
        player.getInventory().update(player);
    }

    public void playerLeft(Player player) {
        if (player != null) {
            inFlight.remove(player.getUuid());
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
        inFlight.clear();
    }
}
