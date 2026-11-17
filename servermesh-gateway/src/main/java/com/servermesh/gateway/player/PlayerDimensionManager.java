package com.servermesh.gateway.player;

import com.servermesh.common.world.MeshDimension;
import com.servermesh.gateway.config.GatewayConfig;

import net.minestom.server.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gateway-side dimension state for real client sessions.
 *
 * Phase 1 keeps one Minestom instance but makes every routing decision capable of
 * being dimension-aware. Portal transfer will use this manager as the single place
 * that changes a player's active mesh layer.
 */
public final class PlayerDimensionManager {
    private final GatewayConfig config;
    private final Map<UUID, String> dimensionsByPlayer = new ConcurrentHashMap<>();

    public PlayerDimensionManager(GatewayConfig config) {
        this.config = config;
    }

    public String defaultDimension() {
        return MeshDimension.normalize(config == null ? MeshDimension.OVERWORLD : config.defaultDimension);
    }

    public String spawnDimension() {
        return MeshDimension.normalize(config == null ? MeshDimension.OVERWORLD : config.spawnDimension);
    }

    public String dimension(Player player) {
        return player == null ? defaultDimension() : dimension(player.getUuid());
    }

    public String dimension(UUID playerId) {
        if (playerId == null) {
            return defaultDimension();
        }
        return dimensionsByPlayer.getOrDefault(playerId, defaultDimension());
    }

    public void setDimension(Player player, String dimension) {
        if (player != null) {
            setDimension(player.getUuid(), dimension);
        }
    }

    public void setDimension(UUID playerId, String dimension) {
        if (playerId != null) {
            dimensionsByPlayer.put(playerId, MeshDimension.normalize(dimension));
        }
    }

    public void remove(Player player) {
        if (player != null) {
            dimensionsByPlayer.remove(player.getUuid());
        }
    }
}
