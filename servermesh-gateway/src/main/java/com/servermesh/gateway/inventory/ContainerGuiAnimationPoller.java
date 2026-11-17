package com.servermesh.gateway.inventory;

import com.servermesh.common.blockentity.BlockEntityRequest;
import com.servermesh.common.blockentity.BlockEntityResponse;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.block.BlockEntityStore;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.nodeapi.MeshNodeClient;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Refreshes Paper-authored GUI animation/progress state for open containers.
 *
 * This is not an item transaction path. It only asks Paper for fresh block entity
 * snapshots for windows that already carry animated GUI properties, then publishes
 * those snapshots into BlockEntityStore. The router's normal authoritative snapshot
 * listener updates viewers on the Minestom tick thread.
 */
public final class ContainerGuiAnimationPoller implements AutoCloseable {
    private final RegionDirectory directory;
    private final MeshNodeClient shardClient;
    private final ShardHealthMonitor healthMonitor;
    private final BlockEntityStore blockEntityStore;
    private final Supplier<Collection<ContainerSession>> openSessions;
    private final AtomicLong sequence;
    private final ExecutorService requestExecutor;
    private final long intervalMillis;
    private final ContainerGuiAnimationApplier animationApplier;
    @SuppressWarnings("unused")
    private final PlayerDimensionManager playerDimensions;
    private final Set<String> pollsInFlight = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "servermesh-gui-animation-poller");
        thread.setDaemon(true);
        return thread;
    });

    public ContainerGuiAnimationPoller(RegionDirectory directory,
                                       MeshNodeClient shardClient,
                                       ShardHealthMonitor healthMonitor,
                                       BlockEntityStore blockEntityStore,
                                       Supplier<Collection<ContainerSession>> openSessions,
                                       AtomicLong sequence,
                                       ExecutorService requestExecutor,
                                       long intervalMillis,
                                       PlayerDimensionManager playerDimensions,
                                       ContainerGuiAnimationApplier animationApplier) {
        this.directory = directory;
        this.shardClient = shardClient;
        this.healthMonitor = healthMonitor;
        this.blockEntityStore = blockEntityStore;
        this.openSessions = openSessions;
        this.sequence = sequence;
        this.requestExecutor = requestExecutor;
        this.intervalMillis = Math.max(50L, intervalMillis);
        this.playerDimensions = playerDimensions;
        this.animationApplier = animationApplier == null ? new ContainerGuiAnimationApplier() : animationApplier;
    }

    public void start() {
        scheduler.scheduleWithFixedDelay(this::safePollOpenAnimatedContainers,
                intervalMillis,
                intervalMillis,
                TimeUnit.MILLISECONDS);
    }

    private void safePollOpenAnimatedContainers() {
        try {
            pollOpenAnimatedContainers();
        } catch (Exception e) {
            System.err.printf("[gateway] GUI animation poll failed: %s%n", e.getMessage());
        }
    }

    private void pollOpenAnimatedContainers() {
        long now = System.currentTimeMillis();
        Map<String, ContainerSession> candidates = new LinkedHashMap<>();
        for (ContainerSession session : snapshotSessions()) {
            if (session == null || session.closed || session.lastAuthoritativeSnapshot == null) {
                continue;
            }
            if (session.inFlightSequence != 0L || session.locallyDirty) {
                // Item transactions are authoritative. Progress refresh resumes as soon as the
                // transaction is ACKed or rolled back.
                continue;
            }
            if (!animationApplier.hasAnimatedProperties(session.lastAuthoritativeSnapshot)) {
                continue;
            }
            if (now - session.lastGuiPollMillis < intervalMillis) {
                continue;
            }
            String key = BlockEntityStore.positionKey(session.dimension, session.position.blockX(), session.position.blockY(), session.position.blockZ());
            candidates.putIfAbsent(key, session);
        }
        for (Map.Entry<String, ContainerSession> entry : candidates.entrySet()) {
            pollAnimatedContainer(entry.getKey(), entry.getValue(), now);
        }
    }

    private void pollAnimatedContainer(String key, ContainerSession representative, long now) {
        if (representative == null || !pollsInFlight.add(key)) {
            return;
        }
        long seq = sequence.incrementAndGet();
        for (ContainerSession session : sessionsForPosition(key)) {
            session.lastGuiPollMillis = now;
            session.guiPollInFlightSequence = seq;
        }
        ShardRoute owner = directory.ownerForBlock(representative.dimension, representative.position.blockX(), representative.position.blockZ());
        if (healthMonitor.isUnavailable(owner.shardId())) {
            finishPoll(key, seq);
            return;
        }
        BlockEntityRequest request = new BlockEntityRequest(
                representative.playerId,
                seq,
                representative.dimension,
                representative.position.blockX(),
                representative.position.blockY(),
                representative.position.blockZ());
        requestExecutor.submit(() -> {
            try {
                BlockEntityResponse response = shardClient.blockEntity(owner, request);
                if (response.ok() && response.snapshot() != null && response.snapshot().hasContainerContents()) {
                    blockEntityStore.upsert(response.snapshot());
                }
            } catch (Exception e) {
                System.err.printf("[gateway] GUI animation poll to %s failed at %d,%d,%d: %s%n",
                        owner.shardId(), representative.position.blockX(), representative.position.blockY(), representative.position.blockZ(), e.getMessage());
            } finally {
                finishPoll(key, seq);
            }
        });
    }

    private void finishPoll(String key, long seq) {
        for (ContainerSession session : sessionsForPosition(key)) {
            if (session.guiPollInFlightSequence == seq) {
                session.guiPollInFlightSequence = 0L;
            }
        }
        pollsInFlight.remove(key);
    }

    private List<ContainerSession> sessionsForPosition(String key) {
        List<ContainerSession> sessions = new ArrayList<>();
        for (ContainerSession session : snapshotSessions()) {
            if (session == null) {
                continue;
            }
            String sessionKey = BlockEntityStore.positionKey(session.dimension, session.position.blockX(), session.position.blockY(), session.position.blockZ());
            if (sessionKey == key) {
                sessions.add(session);
            }
        }
        return sessions;
    }

    private Collection<ContainerSession> snapshotSessions() {
        Collection<ContainerSession> sessions = openSessions == null ? List.of() : openSessions.get();
        return sessions == null ? List.of() : List.copyOf(sessions);
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
        pollsInFlight.clear();
    }
}
