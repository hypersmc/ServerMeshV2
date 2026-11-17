package com.servermesh.gateway.interaction;

import com.servermesh.common.player.PlayerCommandRequest;
import com.servermesh.common.player.PlayerCommandResponse;
import com.servermesh.common.player.PlayerCommandOutput;
import com.servermesh.common.player.PlayerPose;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.backend.BackendPlayerSessionManager;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.minestom.server.entity.Player;
import net.minestom.server.event.player.PlayerPacketEvent;
import net.minestom.server.network.packet.client.play.ClientCommandChatPacket;
import net.minestom.server.network.packet.client.play.ClientSignedCommandChatPacket;

import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

/** Routes non-ServerMesh commands to the player's authoritative Paper shard. */
public final class PlayerCommandRouter implements AutoCloseable {
    private static final GsonComponentSerializer JSON = GsonComponentSerializer.gson();
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final AuthorityRouter authorityRouter;
    private final PlayerDimensionManager playerDimensions;
    private final BackendPlayerSessionManager backendPlayers;
    private final AtomicLong sequence = new AtomicLong();
    private final ExecutorService executor = Executors.newFixedThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "servermesh-player-command");
        thread.setDaemon(true);
        return thread;
    });

    public PlayerCommandRouter(RegionDirectory directory,
                               MeshNodeClient shardClient,
                               ShardHealthMonitor healthMonitor,
                               AuthorityRouter authorityRouter,
                               PlayerDimensionManager playerDimensions,
                               BackendPlayerSessionManager backendPlayers) {
        this.directory = Objects.requireNonNull(directory, "directory");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.authorityRouter = Objects.requireNonNull(authorityRouter, "authorityRouter");
        this.playerDimensions = Objects.requireNonNull(playerDimensions, "playerDimensions");
        this.backendPlayers = backendPlayers;
    }

    public boolean handlePacket(PlayerPacketEvent event) {
        String rawCommand;
        if (event.getPacket() instanceof ClientCommandChatPacket commandPacket) {
            rawCommand = commandPacket.message();
        } else if (event.getPacket() instanceof ClientSignedCommandChatPacket commandPacket) {
            rawCommand = commandPacket.message();
        } else {
            return false;
        }
        String command = normalize(rawCommand);
        if (command == null || isGatewayCommand(command)) {
            return false;
        }

        event.setCancelled(true);
        if (backendPlayers != null && backendPlayers.routeCommand(event.getPlayer(), command)) {
            return true;
        }
        route(event.getPlayer(), command);
        return true;
    }

    private void route(Player player, String command) {
        String authorityShardId = authorityRouter.authorityShardId(player.getUuid());
        if (authorityShardId == null || authorityShardId.isBlank()) {
            player.sendMessage(Component.text("ServerMesh command failed: no authority shard"));
            return;
        }
        if (healthMonitor.isUnavailable(authorityShardId)) {
            player.sendMessage(Component.text("ServerMesh command denied: authority shard "
                    + authorityShardId + " is " + healthMonitor.stateName(authorityShardId)));
            return;
        }
        Optional<ShardRoute> route = directory.byId(authorityShardId);
        if (route.isEmpty()) {
            player.sendMessage(Component.text("ServerMesh command failed: missing shard route " + authorityShardId));
            return;
        }

        var pos = player.getPosition();
        PlayerCommandRequest request = new PlayerCommandRequest(
                player.getUuid(),
                player.getUsername(),
                sequence.incrementAndGet(),
                playerDimensions.dimension(player),
                new PlayerPose(pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch()),
                command
        );
        executor.submit(() -> {
            try {
                PlayerCommandResponse response = shardClient.commandPlayer(route.get(), request);
                if (!player.isOnline()) {
                    return;
                }
                if (!response.ok()) {
                    player.sendMessage(Component.text("ServerMesh command rejected by " + route.get().shardId()
                            + ": " + response.message()));
                    return;
                }
                deliverOutput(player, response);
                System.out.printf("[gateway] command routed player=%s shard=%s command=/%s dispatched=%s outputMessages=%d%n",
                        player.getUsername(), route.get().shardId(), command,
                        response.dispatched(), response.output().size());
            } catch (Exception e) {
                if (player.isOnline()) {
                    player.sendMessage(Component.text("ServerMesh command route to " + route.get().shardId()
                            + " failed: " + e.getMessage()));
                }
            }
        });
    }

    private static void deliverOutput(Player player, PlayerCommandResponse response) {
        if (response.output().isEmpty()) {
            if (!response.message().isBlank()) {
                player.sendMessage(Component.text(response.message()));
            }
            return;
        }
        for (PlayerCommandOutput output : response.output()) {
            player.sendMessage(decode(output));
        }
    }

    private static Component decode(PlayerCommandOutput output) {
        if (output != null && !output.adventureJson().isBlank()) {
            try {
                return JSON.deserialize(output.adventureJson());
            } catch (RuntimeException ignored) {
                // Fall through to the legacy/plain representation supplied by Paper.
            }
        }
        String fallback = output == null ? "" : output.legacyText();
        try {
            return LEGACY.deserialize(fallback);
        } catch (RuntimeException ignored) {
            return Component.text(fallback);
        }
    }

    private static boolean isGatewayCommand(String command) {
        int space = command.indexOf(' ');
        String root = (space < 0 ? command : command.substring(0, space)).toLowerCase(Locale.ROOT);
        return root.equals("servermesh") || root.equals("sm");
    }

    private static String normalize(String command) {
        if (command == null) {
            return null;
        }
        String normalized = command.trim();
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1).trim();
        }
        return normalized.isBlank() ? null : normalized;
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
