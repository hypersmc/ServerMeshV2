package com.servermesh.paper.event;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * First-spike Paper adapter event for mesh-originated block mutations.
 *
 * Normal Bukkit BlockPlaceEvent/BlockBreakEvent require a real Bukkit Player attached to the
 * Paper server. In ServerMesh the real client session is owned by the gateway, so this custom
 * event lets Paper-side test plugins observe/cancel gateway-originated block changes until a
 * deeper shadow-player bridge exists.
 */
public final class ServerMeshBlockMutationEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();

    private final UUID playerId;
    private final String action;
    private final Location location;
    private final Material material;
    private boolean cancelled;

    public ServerMeshBlockMutationEvent(UUID playerId, String action, Location location, Material material) {
        super(false);
        this.playerId = playerId;
        this.action = action;
        this.location = location;
        this.material = material;
    }

    public UUID getPlayerId() {
        return playerId;
    }

    public String getAction() {
        return action;
    }

    public Location getLocation() {
        return location;
    }

    public Material getMaterial() {
        return material;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancelled) {
        this.cancelled = cancelled;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}