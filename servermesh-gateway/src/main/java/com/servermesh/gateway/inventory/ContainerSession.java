package com.servermesh.gateway.inventory;

import com.servermesh.common.blockentity.BlockEntityGuiState;
import com.servermesh.common.blockentity.BlockEntitySnapshot;
import com.servermesh.common.world.MeshDimension;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.inventory.Inventory;

import java.util.Locale;
import java.util.UUID;

/**
 * Runtime state for one player viewing one Paper-backed container through the gateway.
 *
 * This deliberately lives outside BlockInteractionRouter so the router is not the
 * owner of every inventory/session concern. Paper remains authoritative: these
 * fields only track the client's current open window, the last known Paper
 * revision/content hash, and whether a local preview is waiting for Paper ACK.
 */
public final class ContainerSession {
    public final UUID playerId;
    public final BlockVec position;
    public final String shardId;
    public final String dimension;
    public final Inventory inventory;
    public final int inventorySize;

    public volatile long lastSnapshotMillis;
    public volatile long lastRevision;
    public volatile long lastRequestSequence;
    public volatile long inFlightSequence;
    public volatile boolean syncQueued;
    public volatile String queuedReason;
    public volatile boolean closed;
    public volatile boolean locallyDirty;
    public volatile String lastAuthoritativeContentHash;
    public volatile String lastPreviewContentHash;
    public volatile String lastGuiStateHash;
    public volatile long lastGuiPollMillis;
    public volatile long guiPollInFlightSequence;
    public volatile PendingInventoryDrop pendingInventoryDrop;
    public volatile BlockEntityGuiState pendingGuiState;
    public volatile BlockEntitySnapshot lastAuthoritativeSnapshot;

    public ContainerSession(UUID playerId,
                            BlockVec position,
                            String shardId,
                            String dimension,
                            Inventory inventory,
                            int inventorySize,
                            long lastSnapshotMillis,
                            long lastRevision,
                            BlockEntitySnapshot lastAuthoritativeSnapshot,
                            String lastAuthoritativeContentHash) {
        this.playerId = playerId;
        this.position = position;
        this.shardId = shardId;
        this.dimension = MeshDimension.normalize(dimension);
        this.inventory = inventory;
        this.inventorySize = Math.max(0, inventorySize);
        this.lastSnapshotMillis = Math.max(0L, lastSnapshotMillis);
        this.lastRevision = Math.max(0L, lastRevision);
        this.lastAuthoritativeSnapshot = lastAuthoritativeSnapshot;
        this.lastAuthoritativeContentHash = lastAuthoritativeContentHash == null || lastAuthoritativeContentHash.isBlank()
                ? "empty"
                : lastAuthoritativeContentHash;
        this.lastGuiStateHash = lastAuthoritativeSnapshot == null || lastAuthoritativeSnapshot.guiState() == null
                ? BlockEntityGuiState.EMPTY.fingerprint()
                : lastAuthoritativeSnapshot.guiState().fingerprint();
    }

    public String blockType() {
        return lastAuthoritativeSnapshot == null || lastAuthoritativeSnapshot.type() == null
                ? ""
                : lastAuthoritativeSnapshot.type().toLowerCase(Locale.ROOT);
    }
}