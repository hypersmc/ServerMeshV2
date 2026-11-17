package com.servermesh.gateway.inventory;

import com.servermesh.common.workstation.WorkstationSnapshot;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.common.workstation.WorkstationRecipeOption;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.inventory.Inventory;

import java.util.List;
import java.util.UUID;

/** Runtime state for one player's transient workstation window. */
public final class WorkstationSession {
    public final UUID playerId;
    public final BlockVec position;
    public final String shardId;
    public final String dimension;
    public final String blockType;
    public final WorkstationDefinition definition;
    public final Inventory inventory;
    public volatile WorkstationSnapshot lastSnapshot;
    public volatile String selectedRecipeKey;
    public volatile String locallySelectedRecipeKey;
    public volatile String actionData;
    public volatile String anvilRenameText = "";
    public volatile List<WorkstationRecipeOption> recipeOptions = List.of();
    public volatile String stonecutterRecipeOptionSignature = "";
    public volatile long lastRevision;
    public volatile boolean closed;
    public volatile boolean inFlight;
    /**
     * Real queued workstation action while an earlier Paper request is in flight.
     * This prevents stale open/evaluate responses from overwriting a local click and
     * losing items before the follow-up action has a chance to send current slots.
     */
    public volatile String queuedAction;
    public volatile String queuedReason;
    public volatile boolean refreshQueued;
    public volatile boolean pendingTakeToCursor;

    public WorkstationSession(UUID playerId,
                              BlockVec position,
                              String shardId,
                              String dimension,
                              String blockType,
                              WorkstationDefinition definition,
                              Inventory inventory) {
        this.playerId = playerId;
        this.position = position;
        this.shardId = shardId;
        this.dimension = MeshDimension.normalize(dimension);
        this.blockType = blockType;
        this.definition = definition;
        this.inventory = inventory;
    }
}
