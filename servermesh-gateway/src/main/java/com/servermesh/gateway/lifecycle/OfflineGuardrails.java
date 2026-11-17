package com.servermesh.gateway.lifecycle;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.entity.EntityStreamManager;
import com.servermesh.gateway.player.PlayerVisibilityManager;

import java.util.Objects;

/**
 * Central place for the "a shard is not authoritative right now" policy.
 *
 * The individual streaming/routing systems still own their own details, but they all get notified
 * from this one listener. This avoids the previous prototype problem where chunks, entities,
 * players, block routing, and handoff logic each reacted to shard death slightly differently.
 */
public final class OfflineGuardrails implements ShardHealthMonitor.Listener {
    private final AuthorityRouter authorityRouter;
    private final EntityStreamManager entityStreamManager;
    private final PlayerVisibilityManager playerVisibilityManager;

    public OfflineGuardrails(AuthorityRouter authorityRouter,
                      EntityStreamManager entityStreamManager,
                      PlayerVisibilityManager playerVisibilityManager) {
        this.authorityRouter = Objects.requireNonNull(authorityRouter, "authorityRouter");
        this.entityStreamManager = Objects.requireNonNull(entityStreamManager, "entityStreamManager");
        this.playerVisibilityManager = Objects.requireNonNull(playerVisibilityManager, "playerVisibilityManager");
    }

    @Override
    public void shardBecameUnavailable(ShardRoute shard, String stateName) {
        String shardId = shard.shardId();
        authorityRouter.onShardUnavailable(shardId, stateName);
        entityStreamManager.onShardUnavailable(shardId);
        playerVisibilityManager.onShardUnavailable(shardId);
        System.out.printf("[gateway] offline guardrails applied for shard %s (%s)%n", shardId, stateName);
    }

    @Override
    public void shardBecameOnline(ShardRoute shard, boolean initial) {
        if (!initial) {
            authorityRouter.onShardOnline(shard.shardId());
        }
        playerVisibilityManager.refreshNow();
        System.out.printf("[gateway] offline guardrails relaxed for shard %s (initial=%s)%n", shard.shardId(), initial);
    }
}