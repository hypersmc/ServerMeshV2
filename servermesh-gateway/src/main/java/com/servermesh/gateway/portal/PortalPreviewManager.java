package com.servermesh.gateway.portal;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.BlockLayer;
import com.servermesh.common.world.ChunkBiome;
import com.servermesh.common.world.ChunkBlock;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.common.world.PortalCoordinateMapper;
import com.servermesh.common.world.PortalResolveRequest;
import com.servermesh.common.world.PortalResolveResponse;
import com.servermesh.common.world.PrewarmChunksRequest;
import com.servermesh.gateway.chunk.ChunkSnapshotApplier;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.gateway.world.GatewayDimensionInstances;
import com.servermesh.nodeapi.MeshNodeClient;

import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.Block.Getter.Condition;
import net.minestom.server.network.packet.server.play.BlockChangePacket;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-player visual portal preview foundation.
 *
 * The preview is deliberately client-side only: it sends BlockChangePacket values to one
 * player and never mutates the gateway instance or Paper. It is safe to clear by replaying
 * the captured real local gateway blocks back to that player.
 *
 * This pass only previews Nether portals. End portals/gateways need their own visual
 * treatment later because they are horizontal/special-case vanilla portals.
 */
public final class PortalPreviewManager {
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final ShardHealthMonitor healthMonitor;
    private final MeshNodeClient shardClient;
    private final PlayerDimensionManager playerDimensions;
    private final GatewayDimensionInstances instances;
    private final Map<UUID, ActivePreview> activePreviews = new ConcurrentHashMap<>();
    private final Map<UUID, PreviewPrewarm> previewPrewarms = new ConcurrentHashMap<>();
    private final Map<PreviewResolveCacheKey, CachedResolvedPreviewTarget> previewResolveCache = new ConcurrentHashMap<>();
    private final Map<PreviewChunkCacheKey, CachedPreviewChunk> previewSnapshotCache = new ConcurrentHashMap<>();
    private final Map<UUID, ActivePreviewParticles> activePreviewParticles = new ConcurrentHashMap<>();
    private final Map<UUID, PreviewTransferHint> activePreviewTransferHints = new ConcurrentHashMap<>();
    private final Map<UUID, ActivePreviewInteractions> activePreviewInteractions = new ConcurrentHashMap<>();
    private final AtomicLong previewRefreshCount = new AtomicLong();
    private final AtomicLong previewBlocksConsideredCount = new AtomicLong();
    private final AtomicLong previewBlocksChangedCount = new AtomicLong();
    private final AtomicLong previewBlocksUnchangedCount = new AtomicLong();
    private final AtomicLong previewBlocksRestoredCount = new AtomicLong();
    private final AtomicLong previewNoopRefreshCount = new AtomicLong();
    private final AtomicLong previewSendBatchCount = new AtomicLong();
    private final AtomicLong previewBlockPacketCount = new AtomicLong();
    private final AtomicLong previewSurfaceMaskKeepaliveCount = new AtomicLong();
    private final AtomicLong previewSurfaceMaskSuppressedCount = new AtomicLong();
    private volatile ScheduledExecutorService particleExecutor;
    private volatile boolean closed;

    public PortalPreviewManager(GatewayConfig config,
                                RegionDirectory directory,
                                ShardHealthMonitor healthMonitor,
                                MeshNodeClient shardClient,
                                PlayerDimensionManager playerDimensions,
                                GatewayDimensionInstances instances) {
        this.config = Objects.requireNonNull(config, "config");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.playerDimensions = Objects.requireNonNull(playerDimensions, "playerDimensions");
        this.instances = Objects.requireNonNull(instances, "instances");
    }

    /**
     * Starts the movement-independent preview particle emitter. Block preview rendering
     * remains movement/look driven, but particles should continue while a valid preview
     * is already active and the player is standing still.
     */
    public synchronized void start() {
        if (closed || particleExecutor != null) {
            return;
        }
        long interval = Math.max(50L, config.portalPreviewParticleIntervalMillis);
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "servermesh-portal-preview-particles");
            thread.setDaemon(true);
            return thread;
        });
        particleExecutor = executor;
        executor.scheduleWithFixedDelay(() -> {
            if (closed || !config.portalPreviewParticlesEnabled || activePreviewParticles.isEmpty()) {
                return;
            }
            try {
                MinecraftServer.getSchedulerManager().scheduleNextTick(() -> emitPortalPreviewParticlesTick(System.currentTimeMillis()));
            } catch (Throwable error) {
                if (config.portalPreviewDebug) {
                    System.err.printf(Locale.ROOT,
                            "[gateway] portal preview particle tick failed: %s%n",
                            error.getMessage());
                }
            }
        }, interval, interval, TimeUnit.MILLISECONDS);
    }

    public synchronized void close() {
        closed = true;
        ScheduledExecutorService executor = particleExecutor;
        particleExecutor = null;
        if (executor != null) {
            executor.shutdownNow();
        }
        activePreviewParticles.clear();
        activePreviewTransferHints.clear();
        activePreviewInteractions.clear();
    }

    public void update(Player player, Pos position) {
        if (!config.portalPreviewEnabled || player == null || position == null || !player.isOnline()) {
            clear(player);
            return;
        }

        String sourceDimension = playerDimensions.dimension(player);
        PortalSurface portal = findNearestNetherPortalSurface(sourceDimension, position);
        if (portal == null) {
            clear(player);
            return;
        }

        String targetDimension = targetNetherDimension(sourceDimension);
        if (targetDimension == null) {
            clear(player);
            return;
        }

        ActivePreview existing = activePreviews.get(player.getUuid());
        if (!isPortalPreviewActiveForPlayer(portal, position, existing)) {
            clear(player);
            return;
        }

        Direction sourceNormal = previewNormalForPlayer(portal, position, existing);
        Pos requestedTargetCenter = targetPosition(sourceDimension, targetDimension, portalCenterPosition(portal, position));
        Optional<ShardRoute> owner = directory.ownerForBlockIfInBounds(targetDimension, requestedTargetCenter.x(), requestedTargetCenter.z());
        if (owner.isEmpty() || healthMonitor.isUnavailable(owner.get().shardId())) {
            clear(player);
            return;
        }

        ResolvedPreviewTarget resolved = resolvePreviewTarget(owner.get(), sourceDimension, targetDimension, requestedTargetCenter, portal, sourceNormal);
        Pos targetCenter = resolved.position();
        ShardRoute targetOwner = resolved.owner();
        if (targetOwner == null || healthMonitor.isUnavailable(targetOwner.shardId())) {
            clear(player);
            return;
        }

        if (config.portalPreviewTransferBackgroundPrewarmEnabled) {
            prewarmPreviewTarget(player, targetOwner, targetCenter);
        }

        PreviewVolume volume = buildVolume(sourceDimension, portal, position, targetCenter, resolved.targetPortal(), sourceNormal);
        if (volume.localPositions().isEmpty()) {
            clear(player);
            return;
        }

        String previewKey = sourceDimension + "|" + targetDimension + "|" + targetOwner.shardId()
                + "|" + portal.key()
                + "|" + targetCenter.blockX() + ":" + targetCenter.blockY() + ":" + targetCenter.blockZ()
                + "|targetPortal=" + (resolved.targetPortal() == null ? "none" : resolved.targetPortal().key())
                + "|depth=" + volume.depth()
                + "|range=" + volume.lateralExpansion() + ":" + volume.verticalExpansion()
                + "|entryDepth=" + volume.entryGhostDepth()
                + "|clip=" + volume.apertureClipped()
                + "|surface=" + config.portalPreviewSuppressPortalSurface + ":" + config.portalPreviewSuppressSurfaceOnlyAtFullRange
                + ":" + config.portalPreviewApertureReplacementBlock
                + "|floorVisible=" + config.portalPreviewFloorVisibleBelowApertureBlocks + ":" + config.portalPreviewFloorVisibleStartDepthBlocks
                + "|sideVisible=" + config.portalPreviewSideVisibleOutsideApertureBlocks + ":" + config.portalPreviewSideVisibleStartDepthBlocks
                + ":" + config.portalPreviewSideFaceApertureMarginBlocks
                + "|sideFrustumStencil=" + config.portalPreviewSideFrustumStencilEnabled
                + ":" + config.portalPreviewSideFrustumLateralMarginBlocks
                + ":" + config.portalPreviewSideFrustumVerticalMarginBlocks
                + "|frustumSideCandidates=" + config.portalPreviewFrustumSideCandidateExpansionEnabled
                + ":" + config.portalPreviewFrustumSideCandidateMaxBlocks
                + ":" + config.portalPreviewFrustumSideCandidateMarginBlocks
                + "|sideInteriorBand=" + config.portalPreviewSideInteriorBandEnabled
                + ":" + config.portalPreviewSideInteriorBandLateralBlocks
                + ":" + config.portalPreviewSideInteriorBandApertureMarginBlocks
                + ":" + config.portalPreviewSideInteriorBandVerticalMarginBlocks
                + "|sideOwnedBand=" + config.portalPreviewSideOwnedBandEnabled
                + ":" + config.portalPreviewSideOwnedBandLateralBlocks
                + ":" + config.portalPreviewSideOwnedBandDepthBlocks
                + ":" + config.portalPreviewSideOwnedBandVerticalMarginBlocks
                + ":" + config.portalPreviewSideOwnedBandMinRangeProgress
                + "|sideSliceMapper=" + config.portalPreviewSideSliceMapperEnabled
                + ":" + config.portalPreviewSideSliceLateralBlocks
                + ":" + config.portalPreviewSideSliceDepthBlocks
                + ":" + config.portalPreviewSideSliceVerticalMarginBlocks
                + ":" + config.portalPreviewSideSliceApertureMarginBlocks
                + "|samePlaneSideMask=" + config.portalPreviewSamePlaneSideMaskEnabled
                + ":" + config.portalPreviewSamePlaneSideMaskLateralBlocks
                + ":" + config.portalPreviewSamePlaneSideMaskVerticalMarginBlocks
                + ":" + config.portalPreviewSamePlaneSideMaskPreserveFrameBlocks
                + "|sourceFaceClip=" + config.portalPreviewSourceFaceClipMaskEnabled
                + ":" + config.portalPreviewSourceFaceClipMaskDepthBlocks
                + ":" + config.portalPreviewSourceFaceClipMaskLateralBlocks
                + ":" + config.portalPreviewSourceFaceClipMaskVerticalMarginBlocks
                + ":" + config.portalPreviewSourceFaceClipMaskApertureMarginBlocks
                + ":" + config.portalPreviewSourceFaceClipMaskPreserveFrameBlocks
                + "|sideMaskCutoff=" + config.portalPreviewSideMaskCutoffEnabled
                + ":" + config.portalPreviewSideMaskMaxDistanceBlocks
                + ":" + config.portalPreviewSideMaskMinLookDot
                + ":" + config.portalPreviewSideMaskApertureMarginBlocks
                + ":" + config.portalPreviewSideMaskRequireApertureVisible
                + ":" + config.portalPreviewSideMaskViewConeDot
                + ":" + config.portalPreviewSideMaskApertureSampleGrid
                + "|edgeFaceGrid=" + config.portalPreviewEdgeFaceSampleGrid
                + "|lightComp=" + config.portalPreviewLightCompensationEnabled + ":" + config.portalPreviewLightCompensationBlock
                + ":" + config.portalPreviewLightCompensationSearchRadiusBlocks
                + ":" + config.portalPreviewLightCompensationReplaceAir + ":" + config.portalPreviewLightCompensationNearbyCarriers
                + ":" + config.portalPreviewLightCompensationForTargetLights
                + "|entry=" + config.portalPreviewEntryGhostEnabled + ":" + Math.max(0, config.portalPreviewEntryGhostDepthBlocks)
                + ":" + config.portalPreviewEntryGhostFullDistanceBlocks + ":" + config.portalPreviewEntryGhostRampStartDistanceBlocks
                + "|entryClip=" + entryGhostViewKey(portal, position, sourceNormal, volume.entryGhostDepth())
                + "|fade=" + config.portalPreviewFadeAtMaxDepthEnabled + ":" + Math.max(0, config.portalPreviewFadeDepthBlocks) + ":" + config.portalPreviewFadeBlock
                + "|sourceNormal=" + sourceNormal.dx() + ":" + sourceNormal.dz()
                + "|eye=" + apertureClipViewKey(position, volume.apertureClipped())
                + "|fullFit=" + config.portalPreviewRequireFullBlockApertureFit + ":" + config.portalPreviewApertureEdgeInsetBlocks
                + ":" + config.portalPreviewApertureVerticalMarginBlocks
                + "|predictiveOverdraw=" + config.portalPreviewPredictiveOverdrawEnabled
                + ":" + config.portalPreviewPredictiveOverdrawLateralMarginBlocks
                + ":" + config.portalPreviewPredictiveOverdrawVerticalMarginBlocks
                + ":" + config.portalPreviewPredictiveOverdrawMaxDepthBlocks
                + "|maskOnly=splitTargetAndSourceHide"
                + "|localEdgeMask=" + config.portalPreviewLocalEdgeMaskEnabled
                + ":" + config.portalPreviewLocalEdgeMaskLateralBlocks
                + ":" + config.portalPreviewLocalEdgeMaskVerticalBlocks
                + ":" + config.portalPreviewLocalEdgeMaskDepthBlocks
                + ":" + config.portalPreviewLocalEdgeMaskApertureMarginBlocks
                + ":" + config.portalPreviewLocalEdgeMaskPreserveFrameBlocks
                + "|interiorEdgeMask=" + config.portalPreviewInteriorEdgeMaskEnabled
                + ":" + config.portalPreviewInteriorEdgeMaskMaxDepthBlocks
                + ":" + config.portalPreviewInteriorEdgeMaskLateralMarginBlocks
                + ":" + config.portalPreviewInteriorEdgeMaskVerticalMarginBlocks
                + "|ownedAirMask=" + config.portalPreviewOwnedMaskTargetFillEnabled
                + ":direct-depth"
                + ":" + config.portalPreviewTargetAirRaycastDepthBlocks
                + ":" + config.portalPreviewTargetAirMaskBlock
                + "|debugOverlay=" + config.portalPreviewDebugOverlayEnabled
                + ":" + config.portalPreviewDebugOverlayTargetBlock
                + ":" + config.portalPreviewDebugOverlayApertureBlock
                + ":" + config.portalPreviewDebugOverlayOwnedMaskBlock
                + ":" + config.portalPreviewDebugOverlayMaskOnlyBlock;
        long now = System.currentTimeMillis();
        if (existing != null
                && existing.previewKey().equals(previewKey)
                && now - existing.lastRenderedAtMillis() < Math.max(25L, config.portalPreviewRefreshMillis)) {
            refreshPreviewTransferHint(player, sourceDimension, targetDimension, portal, sourceNormal, targetOwner, resolved, now);
            ActivePreview refreshed = maybeResendPortalSurfaceMask(
                    player,
                    portal,
                    previewRangeProgressForPlayer(portal, position),
                    existing,
                    now);
            if (refreshed != existing) {
                activePreviews.replace(player.getUuid(), existing, refreshed);
            }
            return;
        }

        try {
            Direction targetStep = targetPreviewDepthDirection(resolved.targetPortal(), sourceNormal);
            Map<ChunkPos, ChunkSnapshot> snapshots = fetchSnapshots(targetOwner, targetPositionsForFetch(volume.targetPositions(), targetStep));
            List<PreviewBlock> blocks = new ArrayList<>(volume.localPositions().size());
            List<PreviewBlock> apertureMasks = new ArrayList<>(volume.airOnlyPositions().size());
            Map<BlockPos, Block> originalBlocks = new HashMap<>();
            Map<BlockPos, PreviewInteractionBlock> interactionBlocks = new HashMap<>();
            Set<BlockPos> renderedPositions = new HashSet<>(volume.localPositions());
            Block apertureReplacement = config.portalPreviewDebugOverlayEnabled
                    ? portalPreviewDebugOverlayBlock(true, false, false)
                    : portalPreviewApertureReplacementBlock();
            for (int i = 0; i < volume.localPositions().size(); i++) {
                BlockPos local = volume.localPositions().get(i);
                BlockPos target = volume.targetPositions().get(i);
                Block original = realBlock(sourceDimension, local.x(), local.y(), local.z());
                originalBlocks.putIfAbsent(local, original);
                int sampleDepth = volume.depths().get(i);
                boolean apertureMask = volume.airOnlyPositions().contains(local);
                if (apertureMask) {
                    // Keep aperture masks at the end of the packet batch so they
                    // always win over any stale/real portal surface resent earlier
                    // in the same preview refresh. This is especially important
                    // when other gateway paths have just refreshed the local chunk.
                    apertureMasks.add(new PreviewBlock(local, apertureReplacement));
                    continue;
                }

                boolean sourceHideOnly = volume.maskOnlyPositions().contains(local);
                boolean targetFillAllowed = volume.targetFillMaskPositions().contains(local);
                Block fake;
                Block authoritativePreviewBlock = null;
                boolean interactionAllowedForBlock = false;
                if (config.portalPreviewDebugOverlayEnabled) {
                    fake = portalPreviewDebugOverlayBlock(false, sourceHideOnly, targetFillAllowed);
                } else if (sourceHideOnly) {
                    // Mask-only coordinates are owned by the portal view, so the
                    // source-world block must disappear. Do not ray-march deeper
                    // and copy a later target solid block back into this nearer
                    // source coordinate: that collapses depth and makes walls/floors
                    // look like they moved up to the portal. If the direct target
                    // sample is air/missing, use the configured mask block and rely
                    // on deeper preview layers to render real target blocks at their
                    // real depth.
                    if (targetFillAllowed && config.portalPreviewOwnedMaskTargetFillEnabled) {
                        authoritativePreviewBlock = previewBlockAt(snapshots, target, sampleDepth, volume.depth(), targetStep, false);
                        fake = authoritativePreviewBlock;
                        interactionAllowedForBlock = !isPreviewAir(authoritativePreviewBlock);
                        if (isPreviewAir(fake)) {
                            fake = portalPreviewTargetAirMaskBlock();
                        }
                    } else {
                        fake = portalPreviewTargetAirMaskBlock();
                    }
                    fake = applyInlinePreviewLightCompensation(original, fake);
                } else {
                    authoritativePreviewBlock = previewBlockAt(snapshots, target, sampleDepth, volume.depth(), targetStep, false);
                    fake = authoritativePreviewBlock;
                    interactionAllowedForBlock = !isPreviewAir(authoritativePreviewBlock);
                    fake = applyInlinePreviewLightCompensation(original, fake);
                }
                if (interactionAllowedForBlock && authoritativePreviewBlock != null && authoritativePreviewBlock.key() != null) {
                    interactionBlocks.put(local, new PreviewInteractionBlock(target, authoritativePreviewBlock.key().asString(), sampleDepth));
                }
                blocks.add(new PreviewBlock(local, fake));
                if (!config.portalPreviewDebugOverlayEnabled) {
                    addSupplementalPreviewLightCarrier(sourceDimension, local, original, fake, blocks, originalBlocks, renderedPositions);
                }
            }
            if (!apertureMasks.isEmpty()) {
                blocks.addAll(apertureMasks);
            }

            // Materialize the final block state for every preview-owned coordinate. Some
            // positions are intentionally emitted more than once while building the frame
            // (for example aperture masks at the end of the batch); the last value wins.
            // Keeping that final state lets later refreshes send only actual changes.
            Map<BlockPos, Block> nextRenderedBlocks = finalRenderedBlockMap(blocks);
            Set<BlockPos> nextPositions = Set.copyOf(nextRenderedBlocks.keySet());
            previewRefreshCount.incrementAndGet();
            previewBlocksConsideredCount.addAndGet(nextRenderedBlocks.size());

            List<PreviewBlock> packetBlocks = new ArrayList<>();
            if (existing != null) {
                List<PreviewBlock> restores = restoreBlocks(existing, nextPositions);
                if (!restores.isEmpty()) {
                    packetBlocks.addAll(restores);
                    previewBlocksRestoredCount.addAndGet(restores.size());
                }
            }

            long changed = 0L;
            long unchanged = 0L;
            Map<BlockPos, Block> previousRendered = existing == null ? Map.of() : existing.renderedBlocks();
            for (Map.Entry<BlockPos, Block> entry : nextRenderedBlocks.entrySet()) {
                if (config.portalPreviewPacketDiffEnabled
                        && existing != null
                        && Objects.equals(previousRendered.get(entry.getKey()), entry.getValue())) {
                    unchanged++;
                    continue;
                }
                packetBlocks.add(new PreviewBlock(entry.getKey(), entry.getValue()));
                changed++;
            }
            previewBlocksChangedCount.addAndGet(changed);
            previewBlocksUnchangedCount.addAndGet(unchanged);

            long lastSurfaceMaskSentAt = existing == null ? now : existing.lastSurfaceMaskSentAtMillis();
            if (existing != null
                    && config.portalPreviewSuppressPortalSurface
                    && shouldSuppressPortalSurface(previewRangeProgressForPlayer(portal, position))
                    && now - lastSurfaceMaskSentAt >= Math.max(100L, config.portalPreviewSurfaceMaskKeepAliveMillis)) {
                Block replacement = portalPreviewApertureReplacementBlock();
                Map<BlockPos, Block> queuedFinalState = new HashMap<>();
                for (PreviewBlock queued : packetBlocks) {
                    queuedFinalState.put(queued.pos(), queued.block());
                }
                for (BlockPos portalPos : portal.positions()) {
                    if (!Objects.equals(queuedFinalState.get(portalPos), replacement)) {
                        packetBlocks.add(new PreviewBlock(portalPos, replacement));
                    }
                }
                previewSurfaceMaskKeepaliveCount.incrementAndGet();
                lastSurfaceMaskSentAt = now;
            }

            if (packetBlocks.isEmpty()) {
                previewNoopRefreshCount.incrementAndGet();
            } else {
                send(player, packetBlocks);
            }
            activePreviews.put(player.getUuid(), new ActivePreview(
                    previewKey,
                    sourceDimension,
                    portal.key(),
                    sourceNormal,
                    nextPositions,
                    Map.copyOf(originalBlocks),
                    Map.copyOf(nextRenderedBlocks),
                    now,
                    lastSurfaceMaskSentAt));
            activePreviewInteractions.put(player.getUuid(), new ActivePreviewInteractions(
                    MeshDimension.normalize(sourceDimension),
                    MeshDimension.normalize(targetDimension),
                    portal.key(),
                    sourceNormal,
                    portal.axis(),
                    targetStep,
                    resolved.targetPortal() == null ? portal.axis() : resolved.targetPortal().axis(),
                    targetOwner,
                    Map.copyOf(interactionBlocks),
                    now));
            refreshPreviewTransferHint(player, sourceDimension, targetDimension, portal, sourceNormal, targetOwner, resolved, now);
            refreshPortalPreviewParticleContext(player, portal, position, volume, snapshots, now);
            emitPortalPreviewParticles(player.getUuid(), now);
            if (config.portalPreviewDebug) {
                System.out.printf(Locale.ROOT,
                        "[gateway] portal preview %s %s -> %s via %s blocks=%d target=%.2f %.2f %.2f resolved=%s%n",
                        player.getUsername(), sourceDimension, targetDimension, targetOwner.shardId(), blocks.size(),
                        targetCenter.x(), targetCenter.y(), targetCenter.z(), resolved.resolvedByPaper());
            }
        } catch (Exception e) {
            if (config.portalPreviewDebug) {
                System.err.printf("[gateway] portal preview failed for %s: %s%n", player.getUsername(), e.getMessage());
            }
            clear(player);
        }
    }

    public void clear(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUuid();
        previewPrewarms.remove(playerId);
        activePreviewParticles.remove(playerId);
        activePreviewTransferHints.remove(playerId);
        activePreviewInteractions.remove(playerId);
        ActivePreview preview = activePreviews.remove(playerId);
        if (preview != null && player.isOnline()) {
            restore(player, preview);
        }
    }


    /**
     * Maps a client-side preview block back to its authoritative target-side block.
     * This is used by the interaction router for the first pass of through-portal
     * block use/place/break. The preview remains visual-only; this method only
     * exposes the mapping that was already used to draw the fake block for this
     * specific player.
     */
    public Optional<PortalInteractionTarget> interactionTargetFor(Player player,
                                                                  BlockVec sourceBlock,
                                                                  String sourceBlockFace) {
        if (!config.portalThroughBlockInteractionEnabled || player == null || sourceBlock == null || !player.isOnline()) {
            return Optional.empty();
        }
        ActivePreviewInteractions interactions = activePreviewInteractions.get(player.getUuid());
        if (interactions == null || interactions.blocks().isEmpty()) {
            return Optional.empty();
        }
        String currentDimension = MeshDimension.normalize(playerDimensions.dimension(player));
        if (!interactions.sourceDimension().equals(currentDimension)) {
            activePreviewInteractions.remove(player.getUuid(), interactions);
            return Optional.empty();
        }
        long now = System.currentTimeMillis();
        long ttl = Math.max(250L, config.portalThroughBlockInteractionTtlMillis);
        if (now - interactions.updatedAtMillis() > ttl) {
            activePreviewInteractions.remove(player.getUuid(), interactions);
            return Optional.empty();
        }
        PreviewInteractionBlock block = interactions.blocks().get(new BlockPos(sourceBlock.blockX(), sourceBlock.blockY(), sourceBlock.blockZ()));
        if (block == null || block.targetBlockKey() == null || block.targetBlockKey().isBlank()) {
            return Optional.empty();
        }
        ShardRoute owner = interactions.owner();
        if (owner == null || healthMonitor.isUnavailable(owner.shardId())) {
            return Optional.empty();
        }
        String mappedFace = mapBlockFaceThroughPortal(sourceBlockFace, interactions);
        float mappedYaw = mapYawThroughPortal(player.getPosition().yaw(), interactions);
        return Optional.of(new PortalInteractionTarget(
                interactions.sourceDimension(),
                interactions.targetDimension(),
                owner,
                new BlockVec(sourceBlock.blockX(), sourceBlock.blockY(), sourceBlock.blockZ()),
                new BlockVec(block.targetPos().x(), block.targetPos().y(), block.targetPos().z()),
                block.targetBlockKey(),
                mappedFace,
                mappedYaw,
                block.depth()));
    }

    /**
     * Returns the current target-side portal preview mapping needed to project
     * entities back through the source aperture for one viewer. This is a
     * visual-only contract: callers may use it to materialize per-player proxy
     * entities, but real entity authority stays on the target Paper shard.
     */
    public Optional<PortalEntityProjectionContext> entityProjectionContextFor(Player player) {
        if (!config.portalThroughEntityProjectionEnabled || player == null || !player.isOnline()) {
            return Optional.empty();
        }
        ActivePreviewInteractions interactions = activePreviewInteractions.get(player.getUuid());
        if (interactions == null || interactions.blocks().isEmpty()) {
            return Optional.empty();
        }
        String currentDimension = MeshDimension.normalize(playerDimensions.dimension(player));
        if (!interactions.sourceDimension().equals(currentDimension)) {
            activePreviewInteractions.remove(player.getUuid(), interactions);
            return Optional.empty();
        }
        long now = System.currentTimeMillis();
        long ttl = Math.max(250L, config.portalThroughEntityProjectionContextTtlMillis);
        if (now - interactions.updatedAtMillis() > ttl) {
            ActivePreview preview = activePreviews.get(player.getUuid());
            if (preview == null
                    || !interactions.sourceDimension().equals(preview.sourceDimension())
                    || !interactions.portalKey().equals(preview.portalKey())) {
                activePreviewInteractions.remove(player.getUuid(), interactions);
                return Optional.empty();
            }
            interactions = refreshInteractionProjectionContext(player.getUuid(), interactions, now);
        }
        ShardRoute owner = interactions.owner();
        if (owner == null || healthMonitor.isUnavailable(owner.shardId())) {
            return Optional.empty();
        }

        Direction sourceLateral = lateralDirection(interactions.sourceAxis());
        Direction targetLateral = lateralDirection(interactions.targetAxis());
        Direction sourceNormal = interactions.sourceNormal();
        Direction targetNormal = interactions.targetNormal();
        if (sourceLateral == null || targetLateral == null || sourceNormal == null || targetNormal == null) {
            return Optional.empty();
        }

        int maxAnchors = Math.max(32, config.portalThroughEntityProjectionMaxAnchors);
        List<PortalEntityProjectionAnchor> anchors = new ArrayList<>(Math.min(maxAnchors, interactions.blocks().size()));
        double sumX = 0.0D;
        double sumY = 0.0D;
        double sumZ = 0.0D;
        int count = 0;
        for (Map.Entry<BlockPos, PreviewInteractionBlock> entry : interactions.blocks().entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().targetPos() == null) {
                continue;
            }
            BlockPos source = entry.getKey();
            BlockPos target = entry.getValue().targetPos();
            anchors.add(new PortalEntityProjectionAnchor(
                    source.x() + 0.5D,
                    source.y(),
                    source.z() + 0.5D,
                    target.x() + 0.5D,
                    target.y(),
                    target.z() + 0.5D,
                    Math.max(1, entry.getValue().depth())));
            sumX += target.x() + 0.5D;
            sumY += target.y() + 0.5D;
            sumZ += target.z() + 0.5D;
            count++;
            if (anchors.size() >= maxAnchors) {
                break;
            }
        }
        if (anchors.isEmpty() || count <= 0) {
            return Optional.empty();
        }

        return Optional.of(new PortalEntityProjectionContext(
                interactions.sourceDimension(),
                interactions.targetDimension(),
                owner,
                interactions.portalKey(),
                sourceNormal.dx(),
                sourceNormal.dz(),
                targetNormal.dx(),
                targetNormal.dz(),
                sourceLateral.dx(),
                sourceLateral.dz(),
                targetLateral.dx(),
                targetLateral.dz(),
                sumX / count,
                sumY / count,
                sumZ / count,
                List.copyOf(anchors),
                now));
    }

    private ActivePreviewInteractions refreshInteractionProjectionContext(UUID playerId, ActivePreviewInteractions interactions, long now) {
        if (playerId == null || interactions == null) {
            return interactions;
        }
        ActivePreviewInteractions refreshed = new ActivePreviewInteractions(
                interactions.sourceDimension(),
                interactions.targetDimension(),
                interactions.portalKey(),
                interactions.sourceNormal(),
                interactions.sourceAxis(),
                interactions.targetNormal(),
                interactions.targetAxis(),
                interactions.owner(),
                interactions.blocks(),
                now);
        activePreviewInteractions.put(playerId, refreshed);
        return refreshed;
    }

    public void invalidateInteractionPreview(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUuid();
        activePreviewInteractions.remove(playerId);
        ActivePreview preview = activePreviews.remove(playerId);
        if (preview != null && player.isOnline()) {
            restore(player, preview);
        }
    }

    /**
     * Adds or updates one source-preview to target-real block mapping without rebuilding the
     * full portal preview. Through-portal placement uses this for the adjacent block that is
     * about to change on the target side; that coordinate may have been target air and therefore
     * absent from the normal interaction map. Registering it lets the placement path repaint the
     * exact fake preview coordinate instead of briefly restoring source-world portal/frame blocks.
     */
    public void registerInteractionPreviewBlock(Player player, BlockVec sourceBlock, BlockVec targetBlock, int depth) {
        if (player == null || sourceBlock == null || targetBlock == null || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUuid();
        ActivePreviewInteractions interactions = activePreviewInteractions.get(playerId);
        if (interactions == null || interactions.blocks().isEmpty()) {
            return;
        }
        String currentDimension = MeshDimension.normalize(playerDimensions.dimension(player));
        if (!interactions.sourceDimension().equals(currentDimension)) {
            activePreviewInteractions.remove(playerId, interactions);
            return;
        }
        BlockPos sourcePos = new BlockPos(sourceBlock.blockX(), sourceBlock.blockY(), sourceBlock.blockZ());
        BlockPos targetPos = new BlockPos(targetBlock.blockX(), targetBlock.blockY(), targetBlock.blockZ());
        Map<BlockPos, PreviewInteractionBlock> updated = new HashMap<>(interactions.blocks());
        updated.put(sourcePos, new PreviewInteractionBlock(targetPos, null, Math.max(1, depth)));
        activePreviewInteractions.put(playerId, new ActivePreviewInteractions(
                interactions.sourceDimension(),
                interactions.targetDimension(),
                interactions.portalKey(),
                interactions.sourceNormal(),
                interactions.sourceAxis(),
                interactions.targetNormal(),
                interactions.targetAxis(),
                interactions.owner(),
                Map.copyOf(updated),
                System.currentTimeMillis()));
    }

    /**
     * Repaint one through-portal preview coordinate from the authoritative target snapshot.
     * This is intentionally narrower than invalidating the whole preview: simple target-side
     * interactables such as buttons and levers should update their fake preview block without
     * briefly restoring the real source-world portal surface/frame to the client.
     */
    public void repaintInteractionPreviewBlock(Player player, BlockVec sourceBlock, ChunkSnapshot preferredSnapshot) {
        if (player == null || sourceBlock == null || !player.isOnline()) {
            return;
        }
        UUID playerId = player.getUuid();
        ActivePreviewInteractions interactions = activePreviewInteractions.get(playerId);
        if (interactions == null || interactions.blocks().isEmpty()) {
            return;
        }
        String currentDimension = MeshDimension.normalize(playerDimensions.dimension(player));
        if (!interactions.sourceDimension().equals(currentDimension)) {
            activePreviewInteractions.remove(playerId, interactions);
            return;
        }
        BlockPos sourcePos = new BlockPos(sourceBlock.blockX(), sourceBlock.blockY(), sourceBlock.blockZ());
        PreviewInteractionBlock mapped = interactions.blocks().get(sourcePos);
        if (mapped == null) {
            return;
        }
        ShardRoute owner = interactions.owner();
        if (owner == null || healthMonitor.isUnavailable(owner.shardId())) {
            return;
        }

        BlockPos targetPos = mapped.targetPos();
        ChunkPos targetChunk = new ChunkPos(Math.floorDiv(targetPos.x(), 16), Math.floorDiv(targetPos.z(), 16));
        ChunkSnapshot snapshot = usableInteractionSnapshot(preferredSnapshot, interactions.targetDimension(), targetChunk);
        if (snapshot == null) {
            try {
                snapshot = shardClient.chunkSnapshot(owner, targetChunk.x(), targetChunk.z());
            } catch (Exception e) {
                if (config.portalThroughBlockInteractionDebug || config.portalPreviewDebug) {
                    System.err.printf(Locale.ROOT,
                            "[gateway] through-portal precise repaint failed for %s at %s %d,%d,%d: %s%n",
                            player.getUsername(), interactions.targetDimension(), targetPos.x(), targetPos.y(), targetPos.z(), e.getMessage());
                }
                return;
            }
        }
        if (snapshot == null) {
            return;
        }

        Map<ChunkPos, ChunkSnapshot> snapshots = Map.of(targetChunk, snapshot);
        Block rawTargetBlock = rawPreviewBlockAt(snapshots, targetPos);
        if (rawTargetBlock == null || rawTargetBlock.key() == null) {
            return;
        }
        Block fake = previewBlockAt(
                snapshots,
                targetPos,
                Math.max(1, mapped.depth()),
                Math.max(Math.max(1, mapped.depth()), Math.max(1, config.portalPreviewDepthBlocks)),
                interactions.targetNormal(),
                false);
        Block original = realBlock(interactions.sourceDimension(), sourcePos.x(), sourcePos.y(), sourcePos.z());
        fake = applyInlinePreviewLightCompensation(original, fake);
        player.sendPacket(new BlockChangePacket(new BlockVec(sourcePos.x(), sourcePos.y(), sourcePos.z()), fake));

        Map<BlockPos, PreviewInteractionBlock> updated = new HashMap<>(interactions.blocks());
        if (isPreviewAir(rawTargetBlock)) {
            updated.remove(sourcePos);
        } else {
            updated.put(sourcePos, new PreviewInteractionBlock(targetPos, rawTargetBlock.key().asString(), mapped.depth()));
        }
        activePreviewInteractions.put(playerId, new ActivePreviewInteractions(
                interactions.sourceDimension(),
                interactions.targetDimension(),
                interactions.portalKey(),
                interactions.sourceNormal(),
                interactions.sourceAxis(),
                interactions.targetNormal(),
                interactions.targetAxis(),
                interactions.owner(),
                Map.copyOf(updated),
                System.currentTimeMillis()));
    }

    private ChunkSnapshot usableInteractionSnapshot(ChunkSnapshot snapshot, String expectedDimension, ChunkPos expectedChunk) {
        if (snapshot == null || expectedChunk == null) {
            return null;
        }
        if (snapshot.chunkX() != expectedChunk.x() || snapshot.chunkZ() != expectedChunk.z()) {
            return null;
        }
        String snapshotDimension = MeshDimension.normalize(snapshot.dimension());
        if (expectedDimension != null && !MeshDimension.normalize(expectedDimension).equals(snapshotDimension)) {
            return null;
        }
        return snapshot;
    }

    /** Drops only the short-lived transfer resolve hint without disturbing the rendered preview. */
    public void invalidateTransferTarget(Player player) {
        if (player != null) {
            activePreviewTransferHints.remove(player.getUuid());
        }
    }

    /**
     * Returns a Paper-resolved target portal from the visual preview path when it
     * still matches the source portal the player is physically entering. This is
     * intentionally a hint, not authority: transfer still verifies the target
     * shard is online/in-bounds and falls back to the normal resolve path when
     * the hint is missing or stale.
     */
    public Optional<PreviewTransferTarget> transferTargetFor(Player player,
                                                             String sourceDimension,
                                                             String targetDimension,
                                                             String portalType,
                                                             String sourcePortalKey,
                                                             int sourceNormalX,
                                                             int sourceNormalZ,
                                                             String sourcePortalAxis) {
        if (!config.portalPreviewTransferCacheEnabled || player == null || sourcePortalKey == null) {
            return Optional.empty();
        }
        PreviewTransferHint hint = activePreviewTransferHints.get(player.getUuid());
        if (hint == null) {
            return Optional.empty();
        }
        long ttl = Math.max(0L, config.portalPreviewTransferCacheTtlMillis);
        long now = System.currentTimeMillis();
        if (ttl <= 0L || now - hint.cachedAtMillis() > ttl) {
            activePreviewTransferHints.remove(player.getUuid(), hint);
            return Optional.empty();
        }
        String source = MeshDimension.normalize(sourceDimension);
        String target = MeshDimension.normalize(targetDimension);
        String type = portalType == null || portalType.isBlank() ? "nether" : portalType.toLowerCase(Locale.ROOT);
        String axis = sourcePortalAxis == null ? "" : sourcePortalAxis.toLowerCase(Locale.ROOT);
        if (!hint.sourceDimension().equals(source)
                || !hint.targetDimension().equals(target)
                || !hint.portalType().equals(type)
                || !hint.sourcePortalKey().equals(sourcePortalKey)
                || hint.sourceNormalX() != Integer.compare(sourceNormalX, 0)
                || hint.sourceNormalZ() != Integer.compare(sourceNormalZ, 0)
                || !hint.sourcePortalAxis().equals(axis)) {
            return Optional.empty();
        }
        ShardRoute owner = hint.owner();
        PortalResolveResponse response = hint.response();
        if (owner == null || response == null || !response.ok() || healthMonitor.isUnavailable(owner.shardId())) {
            activePreviewTransferHints.remove(player.getUuid(), hint);
            return Optional.empty();
        }
        return Optional.of(new PreviewTransferTarget(owner, response, hint.cachedAtMillis()));
    }

    private void refreshPreviewTransferHint(Player player,
                                            String sourceDimension,
                                            String targetDimension,
                                            PortalSurface sourcePortal,
                                            Direction sourceNormal,
                                            ShardRoute targetOwner,
                                            ResolvedPreviewTarget resolved,
                                            long now) {
        if (!config.portalPreviewTransferCacheEnabled || player == null || sourcePortal == null || sourceNormal == null
                || targetOwner == null || resolved == null || !resolved.resolvedByPaper() || resolved.response() == null
                || !resolved.response().ok() || !resolved.response().hasPortalSurface()) {
            return;
        }
        String source = MeshDimension.normalize(sourceDimension);
        String target = MeshDimension.normalize(targetDimension);
        String axis = sourcePortal.axis().name().toLowerCase(Locale.ROOT);
        int normalX = sourceNormal.dx();
        int normalZ = sourceNormal.dz();
        PreviewTransferHint previous = activePreviewTransferHints.get(player.getUuid());
        long refreshMillis = Math.max(0L, config.portalPreviewTransferResolveRefreshMillis);
        if (previous != null
                && previous.sourceDimension().equals(source)
                && previous.targetDimension().equals(target)
                && previous.sourcePortalKey().equals(sourcePortal.key())
                && previous.sourceNormalX() == normalX
                && previous.sourceNormalZ() == normalZ
                && previous.owner().shardId().equals(targetOwner.shardId())
                && refreshMillis > 0L
                && now - previous.cachedAtMillis() < refreshMillis) {
            return;
        }
        activePreviewTransferHints.put(player.getUuid(), new PreviewTransferHint(
                source,
                target,
                "nether",
                sourcePortal.key(),
                normalX,
                normalZ,
                axis,
                targetOwner,
                resolved.response(),
                now));
    }


    private void prewarmPreviewTarget(Player player, ShardRoute owner, Pos targetCenter) {
        int radius = Math.max(0, config.portalPreviewPrewarmRadiusChunks);
        if (radius <= 0 || player == null || owner == null || targetCenter == null) {
            return;
        }

        int centerChunkX = targetCenter.chunkX();
        int centerChunkZ = targetCenter.chunkZ();
        String key = owner.shardId() + "|" + owner.dimension() + "|" + centerChunkX + ":" + centerChunkZ + "|r=" + radius;
        long now = System.currentTimeMillis();
        PreviewPrewarm previous = previewPrewarms.get(player.getUuid());
        long interval = Math.max(250L, config.portalPreviewPrewarmRefreshMillis);
        if (previous != null && previous.key().equals(key) && now - previous.lastPrewarmedAtMillis() < interval) {
            return;
        }
        previewPrewarms.put(player.getUuid(), new PreviewPrewarm(key, now));

        try {
            shardClient.prewarm(owner, new PrewarmChunksRequest(owner.dimension(), targetCenter.x(), targetCenter.z(), radius));
        } catch (Throwable error) {
            if (config.portalPreviewDebug) {
                System.err.printf(Locale.ROOT,
                        "[gateway] portal preview prewarm request to %s failed: %s%n",
                        owner.shardId(), error.getMessage());
            }
        }

        InstanceContainer targetInstance;
        try {
            targetInstance = instances.instance(owner.dimension());
        } catch (Throwable ignored) {
            return;
        }

        for (int cx = centerChunkX - radius; cx <= centerChunkX + radius; cx++) {
            for (int cz = centerChunkZ - radius; cz <= centerChunkZ + radius; cz++) {
                Optional<ShardRoute> strictOwner = directory.ownerForChunkIfInBounds(owner.dimension(), cx, cz);
                if (strictOwner.isEmpty() || !strictOwner.get().shardId().equals(owner.shardId())) {
                    continue;
                }
                try {
                    shardClient.chunkSnapshot(owner, cx, cz);
                    targetInstance.loadChunk(cx, cz);
                } catch (Throwable error) {
                    if (config.portalPreviewDebug) {
                        System.err.printf(Locale.ROOT,
                                "[gateway] portal preview prewarm chunk %d,%d from %s failed: %s%n",
                                cx, cz, owner.shardId(), error.getMessage());
                    }
                }
            }
        }
    }

    private void restore(Player player, ActivePreview preview) {
        List<PreviewBlock> restores = restoreBlocks(preview, Set.of());
        if (!restores.isEmpty()) {
            send(player, restores);
        }
    }

    private List<PreviewBlock> restoreBlocks(ActivePreview preview, Set<BlockPos> keepPreviewPositions) {
        if (preview == null || preview.positions().isEmpty()) {
            return List.of();
        }
        String dimension = MeshDimension.normalize(preview.sourceDimension());
        List<PreviewBlock> restores = new ArrayList<>(preview.positions().size());
        for (BlockPos pos : preview.positions()) {
            if (keepPreviewPositions != null && keepPreviewPositions.contains(pos)) {
                continue;
            }
            Block real = preview.originalBlocks().get(pos);
            if (real == null) {
                real = realBlock(dimension, pos.x(), pos.y(), pos.z());
            }
            restores.add(new PreviewBlock(pos, real));
        }
        return restores;
    }

    private Map<BlockPos, Block> finalRenderedBlockMap(List<PreviewBlock> blocks) {
        if (blocks == null || blocks.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<BlockPos, Block> rendered = new LinkedHashMap<>();
        for (PreviewBlock previewBlock : blocks) {
            if (previewBlock == null || previewBlock.pos() == null || previewBlock.block() == null) {
                continue;
            }
            // Remove/reinsert so a deliberately-late aperture mask also remains late
            // in the final packet order when its coordinate appeared earlier.
            rendered.remove(previewBlock.pos());
            rendered.put(previewBlock.pos(), previewBlock.block());
        }
        return rendered;
    }

    private void send(Player player, List<PreviewBlock> blocks) {
        if (player == null || blocks == null || blocks.isEmpty()) {
            return;
        }
        previewSendBatchCount.incrementAndGet();
        previewBlockPacketCount.addAndGet(blocks.size());
        for (PreviewBlock block : blocks) {
            player.sendPacket(new BlockChangePacket(new BlockVec(block.pos().x(), block.pos().y(), block.pos().z()), block.block()));
        }
    }

    private ActivePreview maybeResendPortalSurfaceMask(Player player,
                                                       PortalSurface portal,
                                                       double rangeProgress,
                                                       ActivePreview existing,
                                                       long now) {
        if (player == null || portal == null || existing == null || !player.isOnline()) {
            return existing;
        }
        if (!config.portalPreviewSuppressPortalSurface || !shouldSuppressPortalSurface(rangeProgress)) {
            return existing;
        }
        long interval = Math.max(100L, config.portalPreviewSurfaceMaskKeepAliveMillis);
        if (now - existing.lastSurfaceMaskSentAtMillis() < interval) {
            previewSurfaceMaskSuppressedCount.incrementAndGet();
            return existing;
        }

        Block replacement = portalPreviewApertureReplacementBlock();
        List<PreviewBlock> mask = new ArrayList<>(portal.positions().size());
        for (BlockPos pos : portal.positions()) {
            Block previous = existing.renderedBlocks().get(pos);
            if (!config.portalPreviewPacketDiffEnabled || !Objects.equals(previous, replacement)) {
                mask.add(new PreviewBlock(pos, replacement));
            }
        }
        // Even when the state map already contains the mask, this is a deliberate
        // low-frequency keepalive against unrelated chunk/block refreshes replacing
        // client-only portal blocks. It is no longer tied to every movement packet.
        if (mask.isEmpty()) {
            for (BlockPos pos : portal.positions()) {
                mask.add(new PreviewBlock(pos, replacement));
            }
        }
        send(player, mask);
        previewSurfaceMaskKeepaliveCount.incrementAndGet();
        return new ActivePreview(
                existing.previewKey(),
                existing.sourceDimension(),
                existing.portalKey(),
                existing.sourceNormal(),
                existing.positions(),
                existing.originalBlocks(),
                existing.renderedBlocks(),
                existing.lastRenderedAtMillis(),
                now);
    }

    public PortalPreviewPerformanceStats drainPerformanceStats() {
        return new PortalPreviewPerformanceStats(
                activePreviews.size(),
                previewRefreshCount.getAndSet(0L),
                previewBlocksConsideredCount.getAndSet(0L),
                previewBlocksChangedCount.getAndSet(0L),
                previewBlocksUnchangedCount.getAndSet(0L),
                previewBlocksRestoredCount.getAndSet(0L),
                previewNoopRefreshCount.getAndSet(0L),
                previewSendBatchCount.getAndSet(0L),
                previewBlockPacketCount.getAndSet(0L),
                previewSurfaceMaskKeepaliveCount.getAndSet(0L),
                previewSurfaceMaskSuppressedCount.getAndSet(0L));
    }

    private Block portalPreviewApertureReplacementBlock() {
        String key = config.portalPreviewApertureReplacementBlock;
        if (key == null || key.isBlank()) {
            return Block.AIR;
        }
        Block replacement = ChunkSnapshotApplier.block(key);
        return replacement == null ? Block.AIR : replacement;
    }

    private Block portalPreviewDebugOverlayBlock(boolean apertureMask, boolean sourceHideOnly, boolean targetFillAllowed) {
        String key;
        if (apertureMask) {
            key = config.portalPreviewDebugOverlayApertureBlock;
        } else if (sourceHideOnly && targetFillAllowed) {
            key = config.portalPreviewDebugOverlayOwnedMaskBlock;
        } else if (sourceHideOnly) {
            key = config.portalPreviewDebugOverlayMaskOnlyBlock;
        } else {
            key = config.portalPreviewDebugOverlayTargetBlock;
        }
        if (key == null || key.isBlank()) {
            return Block.AIR;
        }
        Block block = ChunkSnapshotApplier.block(key);
        return block == null ? Block.AIR : block;
    }

    private PortalSurface findNearestNetherPortalSurface(String dimension, Pos position) {
        String source = MeshDimension.normalize(dimension);

        // Prefer the portal the player is actually looking through. The older
        // implementation only scanned a small radius around the player, so the
        // preview did not start until the player was almost inside the portal.
        // A look-ray search makes the staged model behave like a real window:
        // if the portal is visible in front of the player, the first shallow
        // preview layer can already be drawn from the portal plane.
        PortalSurface lookedAt = findLookedAtNetherPortalSurface(source, position);
        if (lookedAt != null) {
            return lookedAt;
        }

        int radius = Math.max(1, config.portalPreviewSearchRadiusBlocks);
        int bestDistance = Integer.MAX_VALUE;
        PortalCandidate best = null;
        int baseX = position.blockX();
        int baseY = position.blockY();
        int baseZ = position.blockZ();
        for (int y = baseY - 1; y <= baseY + 2; y++) {
            for (int x = baseX - radius; x <= baseX + radius; x++) {
                for (int z = baseZ - radius; z <= baseZ + radius; z++) {
                    Block block = realBlock(source, x, y, z);
                    if (!isNetherPortal(block)) {
                        continue;
                    }
                    int distance = Math.abs(x - baseX) + Math.abs(y - baseY) + Math.abs(z - baseZ);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = new PortalCandidate(x, y, z, portalAxis(block));
                    }
                }
            }
        }
        return best == null ? null : collectPortalSurface(source, best);
    }

    private PortalSurface findLookedAtNetherPortalSurface(String dimension, Pos position) {
        int maxDistance = Math.max(0, config.portalPreviewLookDistanceBlocks);
        if (maxDistance <= 0) {
            return null;
        }

        LookVector look = lookVector(position);
        double eyeX = position.x();
        double eyeY = position.y() + 1.62D;
        double eyeZ = position.z();

        BlockPos last = null;
        double step = 0.20D;
        for (double distance = 0.40D; distance <= maxDistance; distance += step) {
            int x = (int) Math.floor(eyeX + look.x() * distance);
            int y = (int) Math.floor(eyeY + look.y() * distance);
            int z = (int) Math.floor(eyeZ + look.z() * distance);
            BlockPos current = new BlockPos(x, y, z);
            if (current.equals(last)) {
                continue;
            }
            last = current;

            Block block = realBlock(dimension, x, y, z);
            if (isNetherPortal(block)) {
                return collectPortalSurface(dimension, new PortalCandidate(x, y, z, portalAxis(block)));
            }
        }
        return null;
    }

    private PortalSurface collectPortalSurface(String dimension, PortalCandidate seed) {
        PortalFrameGeometry.Frame frame = PortalFrameGeometry.collectNetherPortalFrame(
                seed.x(), seed.y(), seed.z(), toSharedAxis(seed.axis()),
                (x, y, z) -> realBlock(dimension, x, y, z));
        List<BlockPos> positions = frame.apertureBlocks().stream()
                .map(pos -> new BlockPos(pos.x(), pos.y(), pos.z()))
                .toList();
        return new PortalSurface(fromSharedAxis(frame.axis()), positions, frame.minY(), frame.maxY(),
                frame.minLateral(), frame.maxLateral(), frame.centerX(), frame.centerZ());
    }

    private ResolvedPreviewTarget resolvePreviewTarget(ShardRoute initialOwner,
                                                       String sourceDimension,
                                                       String targetDimension,
                                                       Pos requestedTargetCenter,
                                                       PortalSurface sourcePortal,
                                                       Direction sourceNormal) {
        PreviewResolveCacheKey cacheKey = previewResolveCacheKey(initialOwner, sourceDimension, targetDimension, requestedTargetCenter, sourcePortal, sourceNormal);
        long ttl = Math.max(0L, config.portalPreviewResolveCacheMillis);
        long now = System.currentTimeMillis();
        if (ttl > 0L) {
            CachedResolvedPreviewTarget cached = previewResolveCache.get(cacheKey);
            if (cached != null && now - cached.cachedAtMillis() <= ttl) {
                return cached.target();
            }
        }

        ResolvedPreviewTarget resolved = resolvePreviewTargetUncached(initialOwner, sourceDimension, targetDimension, requestedTargetCenter, sourcePortal, sourceNormal);
        if (ttl > 0L && resolved != null) {
            previewResolveCache.put(cacheKey, new CachedResolvedPreviewTarget(resolved, now));
        }
        return resolved;
    }

    private PreviewResolveCacheKey previewResolveCacheKey(ShardRoute initialOwner,
                                                          String sourceDimension,
                                                          String targetDimension,
                                                          Pos requestedTargetCenter,
                                                          PortalSurface sourcePortal,
                                                          Direction sourceNormal) {
        String shardId = initialOwner == null ? "" : initialOwner.shardId();
        String portalKey = sourcePortal == null ? "none" : sourcePortal.key();
        int normalX = sourceNormal == null ? 0 : sourceNormal.dx();
        int normalZ = sourceNormal == null ? 0 : sourceNormal.dz();
        return new PreviewResolveCacheKey(shardId, MeshDimension.normalize(sourceDimension), MeshDimension.normalize(targetDimension),
                requestedTargetCenter.blockX(), requestedTargetCenter.blockY(), requestedTargetCenter.blockZ(), portalKey, normalX, normalZ);
    }

    private ResolvedPreviewTarget resolvePreviewTargetUncached(ShardRoute initialOwner,
                                                               String sourceDimension,
                                                               String targetDimension,
                                                               Pos requestedTargetCenter,
                                                               PortalSurface sourcePortal,
                                                               Direction sourceNormal) {
        try {
            int requestNormalX = sourceNormal == null ? 0 : sourceNormal.dx();
            int requestNormalZ = sourceNormal == null ? 0 : sourceNormal.dz();
            PortalResolveResponse response = shardClient.resolvePortal(initialOwner, new PortalResolveRequest(
                    sourceDimension,
                    targetDimension,
                    "nether",
                    requestedTargetCenter.x(),
                    requestedTargetCenter.y(),
                    requestedTargetCenter.z(),
                    requestedTargetCenter.yaw(),
                    requestedTargetCenter.pitch(),
                    false,
                    requestNormalX,
                    requestNormalZ,
                    sourcePortal == null ? axisKeyForRequest(sourceNormal) : sourcePortal.axis().name().toLowerCase(Locale.ROOT)
            ));
            if (response.ok()) {
                Pos landing = new Pos(response.x(), response.y(), response.z(), response.yaw(), response.pitch());
                Optional<ShardRoute> landingOwner = directory.ownerForBlockIfInBounds(targetDimension, landing.x(), landing.z());
                ShardRoute owner = landingOwner.orElse(initialOwner);
                TargetPortalSurface targetPortal = targetPortalSurface(response, landing, sourcePortal, sourceNormal);
                return new ResolvedPreviewTarget(owner, landing, true, targetPortal, response);
            }
        } catch (Exception ignored) {
            // Preview is optional. Fall back to the pure coordinate-scaled target if Paper cannot
            // resolve a non-mutating preview destination yet.
        }
        return new ResolvedPreviewTarget(initialOwner, requestedTargetCenter, false, null, null);
    }

    private TargetPortalSurface targetPortalSurface(PortalResolveResponse response,
                                                     Pos landing,
                                                     PortalSurface sourcePortal,
                                                     Direction sourceNormal) {
        if (response == null || !response.hasPortalSurface()) {
            return null;
        }
        Axis axis = "z".equalsIgnoreCase(response.portalAxis()) ? Axis.Z : Axis.X;

        // Paper resolves non-mutating preview requests with the requested compatible
        // target face. Use that response as the authoritative portal-to-portal face
        // instead of re-deriving it from the player's current position. Re-deriving
        // here made the view jump between faces as the camera moved around the frame.
        Direction normal = directionFromNormal(response.portalNormalX(), response.portalNormalZ());
        if (normal == null || !isNormalCompatibleWithAxis(normal, axis)) {
            if (axis == Axis.X) {
                double planeZ = response.portalCenterZ() + 0.5D;
                normal = landing.z() >= planeZ ? Direction.POSITIVE_Z : Direction.NEGATIVE_Z;
            } else {
                double planeX = response.portalCenterX() + 0.5D;
                normal = landing.x() >= planeX ? Direction.POSITIVE_X : Direction.NEGATIVE_X;
            }
        }
        return new TargetPortalSurface(axis, response.portalMinY(), response.portalMaxY(),
                response.portalMinLateral(), response.portalMaxLateral(), response.portalCenterX(), response.portalCenterZ(), normal);
    }

    private Direction mappedPreviewNormal(PortalSurface sourcePortal, Direction sourceNormal, Axis targetAxis) {
        if (sourcePortal == null || sourceNormal == null || targetAxis == null) {
            return null;
        }
        if (sourcePortal.axis() == targetAxis && isNormalCompatibleWithAxis(sourceNormal, targetAxis)) {
            return sourceNormal;
        }
        return null;
    }

    private boolean isNormalCompatibleWithAxis(Direction normal, Axis axis) {
        if (normal == null || axis == null) {
            return false;
        }
        return axis == Axis.X ? normal.dz() != 0 : normal.dx() != 0;
    }


    private String axisKeyForRequest(Direction normal) {
        if (normal == null) {
            return "";
        }
        return normal.dx() != 0 ? "z" : "x";
    }

    private Direction directionFromNormal(int normalX, int normalZ) {
        if (normalX > 0) return Direction.POSITIVE_X;
        if (normalX < 0) return Direction.NEGATIVE_X;
        if (normalZ > 0) return Direction.POSITIVE_Z;
        if (normalZ < 0) return Direction.NEGATIVE_Z;
        return null;
    }

    private PreviewVolume buildVolume(String sourceDimension,
                                      PortalSurface portal,
                                      Pos playerPosition,
                                      Pos targetCenter,
                                      TargetPortalSurface targetPortal,
                                      Direction sourceNormal) {
        int depth = previewDepthForPlayer(portal, playerPosition);
        if (depth <= 0) {
            return new PreviewVolume(List.of(), List.of(), List.of(), Set.of(), Set.of(), Set.of(), 0, 0, 0, 0, false);
        }

        Direction normal = sourceNormal == null ? previewNormalBehindPortal(portal, playerPosition) : sourceNormal;
        Direction lateral = portal.axis() == Axis.X ? Direction.POSITIVE_X : Direction.POSITIVE_Z;
        int targetCenterLateral = portal.axis() == Axis.X ? targetCenter.blockX() : targetCenter.blockZ();
        double rangeProgress = previewRangeProgressForPlayer(portal, playerPosition);
        int maxLateralExpansion = previewExpansionForStage(config.portalPreviewLateralRadiusBlocks, rangeProgress);
        int maxVerticalExpansion = previewExpansionForStage(config.portalPreviewHeightBlocks, rangeProgress);
        int entryGhostDepth = previewEntryGhostDepthForPlayer(portal, playerPosition);
        boolean apertureClipActive = shouldUseApertureClipForStage(rangeProgress);

        List<BlockPos> local = new ArrayList<>();
        List<BlockPos> target = new ArrayList<>();
        List<Integer> depths = new ArrayList<>();
        Set<BlockPos> airOnly = new HashSet<>();
        Set<BlockPos> maskOnly = new HashSet<>();
        Set<BlockPos> targetFillMask = new HashSet<>();
        Set<BlockPos> seenLocal = new HashSet<>();

        // d=0 is only the vanilla portal aperture itself. Keep the obsidian frame
        // and all surrounding source-world blocks real. When a preview is active,
        // the aperture should become the target view; otherwise the purple portal
        // surface overlays the preview and makes it look like the frame was never
        // opened. Distance/stage control is handled by clipping/range, not by
        // keeping the portal surface in place.
        if (config.portalPreviewSuppressPortalSurface && shouldSuppressPortalSurface(rangeProgress)) {
            for (BlockPos portalBlock : portal.positions()) {
                addPreviewPairForPortalCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                        portal.axis() == Axis.X ? portalBlock.x() : portalBlock.z(),
                        portalBlock.y(), lateral, normal, 0, 1, true, false, false, local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
            }
        }

        // Same-plane side blocks immediately beside the aperture are source-world
        // geometry, but because vanilla has no real stencil their inner faces can
        // remain visible as bookshelf/glowstone strips inside the portal window.
        // Hide those blocks with a mask-only layer. Target blocks are still rendered
        // only by the normal depth-preserving target-side volume behind the portal.
        addSamePlaneSideSourceMask(sourceDimension, portal, targetPortal, targetCenter, targetCenterLateral,
                lateral, normal, playerPosition, local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);

        addSourceSideVisibleFaceClipMask(sourceDimension, portal, targetPortal, targetCenter, targetCenterLateral,
                lateral, normal, playerPosition, local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);

        // Render a target-side portal frustum instead of a fixed rectangular prism.
        // The first block behind the aperture stays tight, so side blocks do not get
        // pasted beside the frame. Deeper layers gradually widen to the configured
        // target-side range while the player moves into the portal.
        for (int d = 1; d <= depth; d++) {
            int lateralExpansion = Math.max(
                    Math.max(previewExpansionAtDepth(maxLateralExpansion, d, depth), previewSideExpansionAtDepth(d, rangeProgress)),
                    previewFrustumSideCandidateExpansionAtDepth(portal, playerPosition, d, rangeProgress));
            int verticalExpansion = previewExpansionAtDepth(maxVerticalExpansion, d, depth);
            int floorExpansion = Math.max(verticalExpansion, previewFloorExpansionAtDepth(d));
            for (int y = portal.minY() - floorExpansion; y <= portal.maxY() + verticalExpansion; y++) {
                for (int portalLateral = portal.minLateral() - lateralExpansion;
                     portalLateral <= portal.maxLateral() + lateralExpansion;
                     portalLateral++) {
                    BlockPos localPos = localBlockForPortalCoordinate(portal, portalLateral, y, normal, d);
                    boolean maskOnlyBlock = false;
                    boolean interiorEdgeOwned = false;
                    if (apertureClipActive) {
                        boolean strictlyVisible = isPreviewBlockVisibleThroughPortalAperture(portal, playerPosition, localPos);
                        boolean predictivelyOwned = !strictlyVisible
                                && isPreviewBlockPredictivelyOwnedByPortalView(portal, playerPosition, localPos, d);
                        interiorEdgeOwned = !strictlyVisible
                                && isPreviewBlockInteriorEdgeMaskCandidate(portal, playerPosition, localPos, d);
                        if (!strictlyVisible && !predictivelyOwned && !interiorEdgeOwned) {
                            continue;
                        }
                        // Target-world blocks must only be painted through the real
                        // portal aperture/stencil. Predictive/interior overdraw is a
                        // guard band for hiding source-world leaks, not permission to
                        // draw target blocks beside the frame.
                        maskOnlyBlock = !strictlyVisible;
                    }
                    boolean targetFillMaskBlock = maskOnlyBlock && interiorEdgeOwned;
                    addPreviewPairForPortalCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                            portalLateral, y, lateral, normal, d, d, false, maskOnlyBlock, targetFillMaskBlock, local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
                }
            }
        }

        addPortalLocalSideSliceMapper(portal, targetPortal, targetCenter, targetCenterLateral, lateral, normal,
                playerPosition, depth, local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);

        addPortalLocalSideOwnedBand(portal, targetPortal, targetCenter, targetCenterLateral, lateral, normal,
                playerPosition, rangeProgress, depth, local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);

        addPortalOwnedLocalEdgeMask(sourceDimension, portal, targetPortal, targetCenter, targetCenterLateral, lateral, normal,
                playerPosition, local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);

        // When the player is close to or inside the portal, also project a short
        // destination-side volume on the *player-facing* side of the source portal.
        // This must be bounded to the segment between the player's current eye/body
        // side and the portal plane. The previous implementation always emitted the
        // full configured depth from the portal toward the player side; if the player
        // was only one or two blocks from the frame, the remaining depth landed behind
        // the camera and looked like ghost blocks spawning behind the player.
        if (entryGhostDepth > 0) {
            // Entry ghosting is strictly a source-side, camera-visible cone from
            // the player's eye toward the portal aperture. Do not use the locked
            // target preview normal here after the player has crossed/turned; a
            // stale locked normal is what caused target blocks to appear behind
            // the player and made the world look split.
            Direction currentEntryNormal = previewNormalBehindPortal(portal, playerPosition);
            boolean entrySideMatchesPreviewSide = currentEntryNormal == normal;
            if (entrySideMatchesPreviewSide && isPlayerOnSourceSideOfPortal(portal, playerPosition, currentEntryNormal)) {
                int entryLateralExpansion = Math.max(0, maxLateralExpansion);
                int entryVerticalExpansion = Math.max(0, maxVerticalExpansion);
                for (int d = 1; d <= entryGhostDepth; d++) {
                    int localDepth = -d;
                    int targetDepth = d;
                    for (int y = portal.minY() - entryVerticalExpansion; y <= portal.maxY() + entryVerticalExpansion; y++) {
                        for (int portalLateral = portal.minLateral() - entryLateralExpansion;
                             portalLateral <= portal.maxLateral() + entryLateralExpansion;
                             portalLateral++) {
                            BlockPos localPos = localBlockForPortalCoordinate(portal, portalLateral, y, currentEntryNormal, localDepth);
                            if (!isEntryGhostBlockVisibleFromPlayer(portal, playerPosition, currentEntryNormal, localPos)) {
                                continue;
                            }
                            addPreviewPairForPortalCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                                    portalLateral, y, lateral, currentEntryNormal, localDepth, targetDepth, false, false, false, local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
                        }
                    }
                }
            }
        }
        return new PreviewVolume(local, target, depths, airOnly, maskOnly, targetFillMask, depth, maxLateralExpansion, maxVerticalExpansion, entryGhostDepth, apertureClipActive);
    }

    private BlockPos localBlockForPortalCoordinate(PortalSurface portal,
                                                   int portalLateral,
                                                   int y,
                                                   Direction normal,
                                                   int depth) {
        int x = portal.axis() == Axis.X ? portalLateral : portal.centerX();
        int z = portal.axis() == Axis.Z ? portalLateral : portal.centerZ();
        return new BlockPos(x + normal.dx() * depth, y, z + normal.dz() * depth);
    }

    private void addPreviewPairForPortalCoordinate(PortalSurface portal,
                                                   TargetPortalSurface targetPortal,
                                                   Pos targetCenter,
                                                   int targetCenterLateral,
                                                   int portalLateral,
                                                   int y,
                                                   Direction lateral,
                                                   Direction normal,
                                                   int localDepth,
                                                   int targetDepth,
                                                   boolean airOnlyBlock,
                                                   boolean maskOnlyBlock,
                                                   boolean targetFillMaskBlock,
                                                   List<BlockPos> local,
                                                   List<BlockPos> target,
                                                   List<Integer> depths,
                                                   Set<BlockPos> airOnly,
                                                   Set<BlockPos> maskOnly,
                                                   Set<BlockPos> targetFillMask,
                                                   Set<BlockPos> seenLocal) {
        BlockPos localPos = localBlockForPortalCoordinate(portal, portalLateral, y, normal, localDepth);
        if (!seenLocal.add(localPos)) {
            return;
        }
        int safeTargetDepth = Math.max(1, targetDepth);
        local.add(localPos);
        target.add(targetBlockForPortalCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                portalLateral, y, lateral, normal, safeTargetDepth));
        depths.add(safeTargetDepth);
        if (airOnlyBlock) {
            airOnly.add(localPos);
        }
        if (maskOnlyBlock) {
            maskOnly.add(localPos);
        }
        if (targetFillMaskBlock) {
            targetFillMask.add(localPos);
        }
    }

    private void addPortalLocalSideSliceMapper(PortalSurface portal,
                                               TargetPortalSurface targetPortal,
                                               Pos targetCenter,
                                               int targetCenterLateral,
                                               Direction lateral,
                                               Direction normal,
                                               Pos playerPosition,
                                               int previewDepth,
                                               List<BlockPos> local,
                                               List<BlockPos> target,
                                               List<Integer> depths,
                                               Set<BlockPos> airOnly,
                                               Set<BlockPos> maskOnly,
                                               Set<BlockPos> targetFillMask,
                                               Set<BlockPos> seenLocal) {
        if (!config.portalPreviewSideSliceMapperEnabled || portal == null || targetCenter == null || normal == null || playerPosition == null) {
            return;
        }
        if (!isPortalPreviewSideMaskCleanupAllowed(portal, playerPosition)) {
            return;
        }

        int lateralBlocks = Math.max(0, config.portalPreviewSideSliceLateralBlocks);
        int depthBlocks = Math.max(0, Math.min(Math.max(0, previewDepth), config.portalPreviewSideSliceDepthBlocks));
        if (lateralBlocks <= 0 || depthBlocks <= 0) {
            return;
        }

        int verticalExtra = Math.max(0, (int) Math.ceil(Math.max(0.0D, config.portalPreviewSideSliceVerticalMarginBlocks)));
        int minY = portal.minY() - verticalExtra;
        int maxY = portal.maxY() + verticalExtra;
        double lateralMargin = Math.max(0.0D, Math.min(1.25D, config.portalPreviewSideSliceApertureMarginBlocks));
        double verticalMargin = Math.max(previewApertureVerticalMargin(), Math.max(0.0D, Math.min(2.5D, config.portalPreviewSideSliceVerticalMarginBlocks)));

        // This pass fixes the remaining close-angle side strips without returning
        // to view-wide overdraw. It is portal-local and depth-preserving: for the
        // first left/right target-side columns behind the portal, only blocks whose
        // inner side face actually projects through the source aperture are owned.
        // Owned positions direct-sample the matching target coordinate; if that
        // coordinate is air/missing, the source strip is masked instead of showing
        // overworld bookshelves/smooth stone. No ray-marching or far-wall pull-forward.
        for (int d = 1; d <= depthBlocks; d++) {
            for (int offset = 1; offset <= lateralBlocks; offset++) {
                int lowLateral = portal.minLateral() - offset;
                int highLateral = portal.maxLateral() + offset;
                for (int y = minY; y <= maxY; y++) {
                    addPortalLocalSideSliceCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                            lateral, normal, playerPosition, lowLateral, y, d, true, lateralMargin, verticalMargin,
                            local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
                    addPortalLocalSideSliceCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                            lateral, normal, playerPosition, highLateral, y, d, false, lateralMargin, verticalMargin,
                            local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
                }
            }
        }
    }

    private void addPortalLocalSideSliceCoordinate(PortalSurface portal,
                                                   TargetPortalSurface targetPortal,
                                                   Pos targetCenter,
                                                   int targetCenterLateral,
                                                   Direction lateral,
                                                   Direction normal,
                                                   Pos playerPosition,
                                                   int portalLateral,
                                                   int y,
                                                   int depth,
                                                   boolean lowSide,
                                                   double lateralMargin,
                                                   double verticalMargin,
                                                   List<BlockPos> local,
                                                   List<BlockPos> target,
                                                   List<Integer> depths,
                                                   Set<BlockPos> airOnly,
                                                   Set<BlockPos> maskOnly,
                                                   Set<BlockPos> targetFillMask,
                                                   Set<BlockPos> seenLocal) {
        BlockPos localPos = localBlockForPortalCoordinate(portal, portalLateral, y, normal, depth);
        if (seenLocal.contains(localPos)) {
            return;
        }
        if (!isPortalLocalSideSliceVisibleThroughAperture(portal, playerPosition, localPos, lowSide, lateralMargin, verticalMargin)) {
            return;
        }
        addPreviewPairForPortalCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                portalLateral, y, lateral, normal, depth, depth, false, true, true,
                local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
    }

    private boolean isPortalLocalSideSliceVisibleThroughAperture(PortalSurface portal,
                                                                 Pos playerPosition,
                                                                 BlockPos localPos,
                                                                 boolean lowSide,
                                                                 double lateralMargin,
                                                                 double verticalMargin) {
        if (portal == null || playerPosition == null || localPos == null) {
            return false;
        }

        double edgeInset = Math.max(0.0D, Math.min(0.30D, config.portalPreviewApertureEdgeInsetBlocks * 0.45D));
        double minX = localPos.x() + edgeInset;
        double maxX = localPos.x() + 1.0D - edgeInset;
        double minY = localPos.y() + edgeInset;
        double maxY = localPos.y() + 1.0D - edgeInset;
        double minZ = localPos.z() + edgeInset;
        double maxZ = localPos.z() + 1.0D - edgeInset;

        boolean projectedThroughSoftAperture;
        if (portal.axis() == Axis.X) {
            double faceX = lowSide ? maxX : minX;
            projectedThroughSoftAperture = isPreviewFaceGridProjectedThroughAperture(portal, playerPosition,
                    faceX, faceX, minY, maxY, minZ, maxZ, lateralMargin, verticalMargin);
        } else {
            double faceZ = lowSide ? maxZ : minZ;
            projectedThroughSoftAperture = isPreviewFaceGridProjectedThroughAperture(portal, playerPosition,
                    minX, maxX, minY, maxY, faceZ, faceZ, lateralMargin, verticalMargin);
        }
        if (!projectedThroughSoftAperture) {
            return false;
        }

        // The soft aperture margin above intentionally lets the side-slice pass
        // stay alive at shallow angles, but it is not enough to decide that a
        // target-side block may be painted. Finish with a hard stencil test: at
        // least one point on the candidate's visible inner side face must have an
        // eye-to-point segment that crosses the source portal plane inside the
        // actual portal aperture. This prevents glowstone/bookshelf side columns
        // from being copied around the outside of the obsidian frame.
        return isPortalLocalSideCandidateStrictlyVisibleThroughAperture(portal, playerPosition, localPos, lowSide);
    }

    private boolean isPortalLocalSideCandidateStrictlyVisibleThroughAperture(PortalSurface portal,
                                                                            Pos playerPosition,
                                                                            BlockPos localPos,
                                                                            boolean lowSide) {
        if (portal == null || playerPosition == null || localPos == null) {
            return false;
        }

        double edgeInset = Math.max(0.0D, Math.min(0.35D, config.portalPreviewApertureEdgeInsetBlocks * 0.45D));
        double minX = localPos.x() + edgeInset;
        double maxX = localPos.x() + 1.0D - edgeInset;
        double minY = localPos.y() + edgeInset;
        double maxY = localPos.y() + 1.0D - edgeInset;
        double minZ = localPos.z() + edgeInset;
        double maxZ = localPos.z() + 1.0D - edgeInset;

        double hardLateralMargin = portalPreviewHardSideApertureMargin();
        double hardVerticalMargin = portalPreviewHardSideApertureMargin();
        if (portal.axis() == Axis.X) {
            double faceX = lowSide ? maxX : minX;
            return isPreviewFaceGridStrictlyProjectedThroughAperture(portal, playerPosition,
                    faceX, faceX, minY, maxY, minZ, maxZ, hardLateralMargin, hardVerticalMargin);
        }
        double faceZ = lowSide ? maxZ : minZ;
        return isPreviewFaceGridStrictlyProjectedThroughAperture(portal, playerPosition,
                minX, maxX, minY, maxY, faceZ, faceZ, hardLateralMargin, hardVerticalMargin);
    }

    private boolean isPreviewFaceGridStrictlyProjectedThroughAperture(PortalSurface portal,
                                                                      Pos playerPosition,
                                                                      double minX,
                                                                      double maxX,
                                                                      double minY,
                                                                      double maxY,
                                                                      double minZ,
                                                                      double maxZ,
                                                                      double lateralMargin,
                                                                      double verticalMargin) {
        int samples = Math.max(3, Math.min(9, config.portalPreviewEdgeFaceSampleGrid));
        for (int ix = 0; ix < samples; ix++) {
            double x = lerp(minX, maxX, sampleFraction(ix, samples));
            for (int iy = 0; iy < samples; iy++) {
                double y = lerp(minY, maxY, sampleFraction(iy, samples));
                for (int iz = 0; iz < samples; iz++) {
                    double z = lerp(minZ, maxZ, sampleFraction(iz, samples));
                    PortalProjection projection = projectPointToPortalAperture(portal, playerPosition, x, y, z);
                    if (projection != null && isProjectionInsideAperture(portal, projection, lateralMargin, verticalMargin)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private double portalPreviewHardSideApertureMargin() {
        // Tiny numerical tolerance only. Do not use the wider side-slice/edge-band
        // margins here; those are guard bands for source cleanup, not permission to
        // render target blocks outside the real portal aperture.
        return Math.max(0.0D, Math.min(0.04D, config.portalPreviewRayMarginBlocks * 0.25D));
    }

    private boolean isPreviewFaceGridProjectedThroughAperture(PortalSurface portal,
                                                              Pos playerPosition,
                                                              double minX,
                                                              double maxX,
                                                              double minY,
                                                              double maxY,
                                                              double minZ,
                                                              double maxZ,
                                                              double lateralMargin,
                                                              double verticalMargin) {
        int samples = Math.max(2, Math.min(9, config.portalPreviewEdgeFaceSampleGrid));
        for (int ix = 0; ix < samples; ix++) {
            double x = lerp(minX, maxX, sampleFraction(ix, samples));
            for (int iy = 0; iy < samples; iy++) {
                double y = lerp(minY, maxY, sampleFraction(iy, samples));
                for (int iz = 0; iz < samples; iz++) {
                    double z = lerp(minZ, maxZ, sampleFraction(iz, samples));
                    if (isPreviewSampleInsidePortalAperture(portal, playerPosition, x, y, z, lateralMargin, verticalMargin)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private void addPortalLocalSideOwnedBand(PortalSurface portal,
                                             TargetPortalSurface targetPortal,
                                             Pos targetCenter,
                                             int targetCenterLateral,
                                             Direction lateral,
                                             Direction normal,
                                             Pos playerPosition,
                                             double rangeProgress,
                                             int previewDepth,
                                             List<BlockPos> local,
                                             List<BlockPos> target,
                                             List<Integer> depths,
                                             Set<BlockPos> airOnly,
                                             Set<BlockPos> maskOnly,
                                             Set<BlockPos> targetFillMask,
                                             Set<BlockPos> seenLocal) {
        if (!config.portalPreviewSideOwnedBandEnabled || portal == null || targetCenter == null || normal == null) {
            return;
        }
        if (!isPortalPreviewSideMaskCleanupAllowed(portal, playerPosition)) {
            return;
        }

        int lateralBlocks = Math.max(0, config.portalPreviewSideOwnedBandLateralBlocks);
        int depthBlocks = Math.max(0, Math.min(Math.max(0, previewDepth), config.portalPreviewSideOwnedBandDepthBlocks));
        if (lateralBlocks <= 0 || depthBlocks <= 0) {
            return;
        }

        double minProgress = Math.max(0.0D, Math.min(1.0D, config.portalPreviewSideOwnedBandMinRangeProgress));
        if (rangeProgress + 1.0E-6D < minProgress) {
            return;
        }

        int verticalExtra = Math.max(0, (int) Math.ceil(Math.max(0.0D, config.portalPreviewSideOwnedBandVerticalMarginBlocks)));
        int minY = portal.minY() - verticalExtra;
        int maxY = portal.maxY() + verticalExtra;

        // The strict ray/face stencils handle most of the view, but very close to
        // the frame a vanilla client can still expose source-world side strips
        // because there is no real portal stencil. This band is portal-local rather
        // than camera/view-predicted: only the first few target-side depth layers
        // and the first few left/right columns are owned. Each owned coordinate
        // still samples only its direct mapped target block. If the target is air,
        // the source block is masked; we never search deeper and copy a far wall
        // forward.
        for (int d = 1; d <= depthBlocks; d++) {
            for (int offset = 1; offset <= lateralBlocks; offset++) {
                int lowLateral = portal.minLateral() - offset;
                int highLateral = portal.maxLateral() + offset;
                for (int y = minY; y <= maxY; y++) {
                    addPortalLocalSideOwnedBandCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                            lateral, normal, playerPosition, lowLateral, y, d, true,
                            local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
                    addPortalLocalSideOwnedBandCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                            lateral, normal, playerPosition, highLateral, y, d, false,
                            local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
                }
            }
        }
    }

    private void addPortalLocalSideOwnedBandCoordinate(PortalSurface portal,
                                                       TargetPortalSurface targetPortal,
                                                       Pos targetCenter,
                                                       int targetCenterLateral,
                                                       Direction lateral,
                                                       Direction normal,
                                                       Pos playerPosition,
                                                       int portalLateral,
                                                       int y,
                                                       int depth,
                                                       boolean lowSide,
                                                       List<BlockPos> local,
                                                       List<BlockPos> target,
                                                       List<Integer> depths,
                                                       Set<BlockPos> airOnly,
                                                       Set<BlockPos> maskOnly,
                                                       Set<BlockPos> targetFillMask,
                                                       Set<BlockPos> seenLocal) {
        BlockPos localPos = localBlockForPortalCoordinate(portal, portalLateral, y, normal, depth);
        if (seenLocal.contains(localPos)) {
            return;
        }
        if (!isPortalLocalSideCandidateStrictlyVisibleThroughAperture(portal, playerPosition, localPos, lowSide)) {
            return;
        }
        addPreviewPairForPortalCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                portalLateral, y, lateral, normal, depth, depth, false, true, true,
                local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
    }

    private void addSamePlaneSideSourceMask(String sourceDimension,
                                            PortalSurface portal,
                                            TargetPortalSurface targetPortal,
                                            Pos targetCenter,
                                            int targetCenterLateral,
                                            Direction lateral,
                                            Direction normal,
                                            Pos playerPosition,
                                            List<BlockPos> local,
                                            List<BlockPos> target,
                                            List<Integer> depths,
                                            Set<BlockPos> airOnly,
                                            Set<BlockPos> maskOnly,
                                            Set<BlockPos> targetFillMask,
                                            Set<BlockPos> seenLocal) {
        if (!config.portalPreviewSamePlaneSideMaskEnabled || portal == null || targetCenter == null || normal == null) {
            return;
        }
        if (!isPortalPreviewSideMaskCleanupAllowed(portal, playerPosition)) {
            return;
        }

        int band = Math.max(0, config.portalPreviewSamePlaneSideMaskLateralBlocks);
        if (band <= 0) {
            return;
        }

        String dimension = MeshDimension.normalize(sourceDimension);
        double verticalMargin = Math.max(0.0D, Math.min(1.0D, config.portalPreviewSamePlaneSideMaskVerticalMarginBlocks));
        int minY = portal.minY() - (int) Math.floor(verticalMargin);
        int maxY = portal.maxY() + (int) Math.floor(verticalMargin);

        for (int offset = 1; offset <= band; offset++) {
            int lowLateral = portal.minLateral() - offset;
            int highLateral = portal.maxLateral() + offset;
            for (int y = minY; y <= maxY; y++) {
                addSamePlaneSideMaskCoordinate(dimension, portal, targetPortal, targetCenter, targetCenterLateral,
                        lateral, normal, lowLateral, y, local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
                addSamePlaneSideMaskCoordinate(dimension, portal, targetPortal, targetCenter, targetCenterLateral,
                        lateral, normal, highLateral, y, local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
            }
        }
    }

    private void addSamePlaneSideMaskCoordinate(String sourceDimension,
                                                PortalSurface portal,
                                                TargetPortalSurface targetPortal,
                                                Pos targetCenter,
                                                int targetCenterLateral,
                                                Direction lateral,
                                                Direction normal,
                                                int portalLateral,
                                                int y,
                                                List<BlockPos> local,
                                                List<BlockPos> target,
                                                List<Integer> depths,
                                                Set<BlockPos> airOnly,
                                                Set<BlockPos> maskOnly,
                                                Set<BlockPos> targetFillMask,
                                                Set<BlockPos> seenLocal) {
        BlockPos localPos = localBlockForPortalCoordinate(portal, portalLateral, y, normal, 0);
        if (seenLocal.contains(localPos)) {
            return;
        }

        Block real = realBlock(sourceDimension, localPos.x(), localPos.y(), localPos.z());
        if (config.portalPreviewSamePlaneSideMaskPreserveFrameBlocks && isPortalFrameBlock(real)) {
            return;
        }

        // Do not paint target blocks on the source plane. This is only a source
        // visibility mask for the one-block-wide side strips that a vanilla block
        // renderer cannot partially stencil. Deeper target-side blocks are still
        // drawn by the ordinary preview volume at their real depth.
        addPreviewPairForPortalCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                portalLateral, y, lateral, normal, 0, 1, false, true, false,
                local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
    }


    private boolean isPortalPreviewSideMaskCleanupAllowed(PortalSurface portal, Pos playerPosition) {
        if (!config.portalPreviewSideMaskCutoffEnabled) {
            return true;
        }
        if (portal == null || playerPosition == null) {
            return false;
        }

        double maxDistance = Math.max(0.25D, config.portalPreviewSideMaskMaxDistanceBlocks);
        double distance = Math.abs(signedDistanceToPortalPlane(portal, playerPosition));
        if (distance > maxDistance) {
            return false;
        }

        if (!config.portalPreviewSideMaskRequireApertureVisible) {
            return true;
        }

        return isPortalApertureVisibleToCamera(portal, playerPosition);
    }

    private boolean isPortalApertureVisibleToCamera(PortalSurface portal, Pos playerPosition) {
        if (portal == null || playerPosition == null) {
            return false;
        }

        LookVector look = lookVector(playerPosition);
        double margin = Math.max(0.0D, Math.min(2.0D, config.portalPreviewSideMaskApertureMarginBlocks));
        double verticalMargin = Math.max(previewApertureVerticalMargin(), margin);

        // Fast path: the crosshair ray hits the aperture. This handles the centered
        // and normal close-entry cases without requiring the view to point straight
        // along the portal normal. The previous gate used a portal-normal dot and
        // disabled side cleanup at valid shallow viewing angles.
        PortalRayHit hit = intersectLookRayWithPortalPlane(portal, playerPosition, look);
        if (hit != null && isProjectionInsideAperture(portal, new PortalProjection(hit.lateral(), hit.y()), margin, verticalMargin)) {
            return true;
        }

        // Peripheral path: the player may be close and looking at the side/floor edge
        // while the aperture is still visibly in the camera frustum. Approximate this
        // with a small set of portal-plane samples and a configurable view cone. This
        // keeps side cleanup alive for real aperture views, but still lets it shut off
        // when the player is looking beside/around the frame.
        double minConeDot = Math.max(-0.25D, Math.min(0.99D, config.portalPreviewSideMaskViewConeDot));
        int samples = Math.max(2, Math.min(7, config.portalPreviewSideMaskApertureSampleGrid));
        double eyeX = playerPosition.x();
        double eyeY = playerPosition.y() + 1.62D;
        double eyeZ = playerPosition.z();
        double plane = portal.axis() == Axis.X ? portal.centerZ() + 0.5D : portal.centerX() + 0.5D;

        for (int lateralIndex = 0; lateralIndex < samples; lateralIndex++) {
            double lateralValue = lerp(portal.minLateral(), portal.maxLateral() + 1.0D, sampleFraction(lateralIndex, samples));
            for (int yIndex = 0; yIndex < samples; yIndex++) {
                double y = lerp(portal.minY(), portal.maxY() + 1.0D, sampleFraction(yIndex, samples));
                double sampleX = portal.axis() == Axis.X ? lateralValue : plane;
                double sampleZ = portal.axis() == Axis.X ? plane : lateralValue;
                double dx = sampleX - eyeX;
                double dy = y - eyeY;
                double dz = sampleZ - eyeZ;
                double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (len < 1.0E-6D) {
                    continue;
                }
                double dot = (dx * look.x() + dy * look.y() + dz * look.z()) / len;
                if (dot >= minConeDot) {
                    return true;
                }
            }
        }
        return false;
    }


    private void addSourceSideVisibleFaceClipMask(String sourceDimension,
                                                  PortalSurface portal,
                                                  TargetPortalSurface targetPortal,
                                                  Pos targetCenter,
                                                  int targetCenterLateral,
                                                  Direction lateral,
                                                  Direction normal,
                                                  Pos playerPosition,
                                                  List<BlockPos> local,
                                                  List<BlockPos> target,
                                                  List<Integer> depths,
                                                  Set<BlockPos> airOnly,
                                                  Set<BlockPos> maskOnly,
                                                  Set<BlockPos> targetFillMask,
                                                  Set<BlockPos> seenLocal) {
        if (!config.portalPreviewSourceFaceClipMaskEnabled || portal == null || targetCenter == null || normal == null || playerPosition == null) {
            return;
        }

        if (!isPortalPreviewSideMaskCleanupAllowed(portal, playerPosition)) {
            return;
        }

        int lateralBlocks = Math.max(0, config.portalPreviewSourceFaceClipMaskLateralBlocks);
        int sourceDepth = Math.max(0, config.portalPreviewSourceFaceClipMaskDepthBlocks);
        if (lateralBlocks <= 0 || sourceDepth <= 0) {
            return;
        }

        String dimension = MeshDimension.normalize(sourceDimension);
        double verticalMargin = Math.max(0.0D, Math.min(2.5D, config.portalPreviewSourceFaceClipMaskVerticalMarginBlocks));
        int minY = portal.minY() - (int) Math.ceil(verticalMargin);
        int maxY = portal.maxY() + (int) Math.ceil(verticalMargin);

        // This is a source-side clip mask, not a target render layer. The remaining
        // bookshelf/smooth-stone leak happens when the player is close to the
        // frame: local source-side side faces between the eye and the portal plane
        // remain visible because vanilla has no true stencil. Project those source
        // faces forward to the portal plane; if they would cover the aperture, hide
        // them so the already-rendered target-side volume can be seen behind the
        // opening. Do not fill them with target blocks and do not ray-march.
        for (int sourceD = 1; sourceD <= sourceDepth; sourceD++) {
            int localDepth = -sourceD;
            for (int offset = 1; offset <= lateralBlocks; offset++) {
                int lowLateral = portal.minLateral() - offset;
                int highLateral = portal.maxLateral() + offset;
                for (int y = minY; y <= maxY; y++) {
                    addSourceSideFaceClipCoordinate(dimension, portal, targetPortal, targetCenter, targetCenterLateral,
                            lateral, normal, playerPosition, lowLateral, y, localDepth, true,
                            local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
                    addSourceSideFaceClipCoordinate(dimension, portal, targetPortal, targetCenter, targetCenterLateral,
                            lateral, normal, playerPosition, highLateral, y, localDepth, false,
                            local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
                }
            }
        }
    }

    private void addSourceSideFaceClipCoordinate(String sourceDimension,
                                                 PortalSurface portal,
                                                 TargetPortalSurface targetPortal,
                                                 Pos targetCenter,
                                                 int targetCenterLateral,
                                                 Direction lateral,
                                                 Direction normal,
                                                 Pos playerPosition,
                                                 int portalLateral,
                                                 int y,
                                                 int localDepth,
                                                 boolean lowSide,
                                                 List<BlockPos> local,
                                                 List<BlockPos> target,
                                                 List<Integer> depths,
                                                 Set<BlockPos> airOnly,
                                                 Set<BlockPos> maskOnly,
                                                 Set<BlockPos> targetFillMask,
                                                 Set<BlockPos> seenLocal) {
        BlockPos localPos = localBlockForPortalCoordinate(portal, portalLateral, y, normal, localDepth);
        if (seenLocal.contains(localPos)) {
            return;
        }

        Block real = realBlock(sourceDimension, localPos.x(), localPos.y(), localPos.z());
        if (isPreviewAir(real)) {
            return;
        }
        if (config.portalPreviewSourceFaceClipMaskPreserveFrameBlocks && isPortalFrameBlock(real)) {
            return;
        }

        if (!isSourceSideFaceProjectedThroughAperture(portal, playerPosition, localPos, lowSide)) {
            return;
        }

        addPreviewPairForPortalCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                portalLateral, y, lateral, normal, localDepth, Math.max(1, -localDepth), false, true, false,
                local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
    }

    private boolean isSourceSideFaceProjectedThroughAperture(PortalSurface portal,
                                                             Pos playerPosition,
                                                             BlockPos localPos,
                                                             boolean lowSide) {
        if (portal == null || playerPosition == null || localPos == null) {
            return false;
        }

        double edgeInset = Math.max(0.0D, Math.min(0.20D, config.portalPreviewApertureEdgeInsetBlocks * 0.35D));
        double minX = localPos.x() + edgeInset;
        double maxX = localPos.x() + 1.0D - edgeInset;
        double minY = localPos.y() + edgeInset;
        double maxY = localPos.y() + 1.0D - edgeInset;
        double minZ = localPos.z() + edgeInset;
        double maxZ = localPos.z() + 1.0D - edgeInset;
        double lateralMargin = Math.max(0.0D, Math.min(0.75D, config.portalPreviewSourceFaceClipMaskApertureMarginBlocks));
        double verticalMargin = Math.max(previewApertureVerticalMargin(),
                Math.max(0.0D, Math.min(2.5D, config.portalPreviewSourceFaceClipMaskVerticalMarginBlocks)));

        // Sample the inner lateral face of the source block. This is the face that
        // visually cuts into the portal opening at close left/right angles. The ray
        // is extended through the source face to the portal plane, unlike normal
        // target preview samples where the portal plane lies between the eye and
        // the target block.
        if (portal.axis() == Axis.X) {
            double faceX = lowSide ? maxX : minX;
            return isSourceFaceGridProjectedThroughAperture(portal, playerPosition,
                    faceX, faceX, minY, maxY, minZ, maxZ, lateralMargin, verticalMargin);
        }
        double faceZ = lowSide ? maxZ : minZ;
        return isSourceFaceGridProjectedThroughAperture(portal, playerPosition,
                minX, maxX, minY, maxY, faceZ, faceZ, lateralMargin, verticalMargin);
    }

    private boolean isSourceFaceGridProjectedThroughAperture(PortalSurface portal,
                                                             Pos playerPosition,
                                                             double minX,
                                                             double maxX,
                                                             double minY,
                                                             double maxY,
                                                             double minZ,
                                                             double maxZ,
                                                             double lateralMargin,
                                                             double verticalMargin) {
        int samples = Math.max(2, Math.min(9, config.portalPreviewEdgeFaceSampleGrid));
        for (int ix = 0; ix < samples; ix++) {
            double x = lerp(minX, maxX, sampleFraction(ix, samples));
            for (int iy = 0; iy < samples; iy++) {
                double y = lerp(minY, maxY, sampleFraction(iy, samples));
                for (int iz = 0; iz < samples; iz++) {
                    double z = lerp(minZ, maxZ, sampleFraction(iz, samples));
                    PortalProjection projection = projectEyeRayThroughPointToPortalPlane(portal, playerPosition, x, y, z);
                    if (projection != null && isProjectionInsideAperture(portal, projection, lateralMargin, verticalMargin)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private PortalProjection projectEyeRayThroughPointToPortalPlane(PortalSurface portal,
                                                                    Pos playerPosition,
                                                                    double pointX,
                                                                    double pointY,
                                                                    double pointZ) {
        double eyeX = playerPosition.x();
        double eyeY = playerPosition.y() + 1.62D;
        double eyeZ = playerPosition.z();
        double dx = pointX - eyeX;
        double dy = pointY - eyeY;
        double dz = pointZ - eyeZ;

        double t;
        double hitLateral;
        double hitY;
        if (portal.axis() == Axis.X) {
            if (Math.abs(dz) < 1.0E-6D) {
                return null;
            }
            double planeZ = portal.centerZ() + 0.5D;
            t = (planeZ - eyeZ) / dz;
            if (t < 0.95D) {
                return null;
            }
            hitLateral = eyeX + dx * t;
            hitY = eyeY + dy * t;
        } else {
            if (Math.abs(dx) < 1.0E-6D) {
                return null;
            }
            double planeX = portal.centerX() + 0.5D;
            t = (planeX - eyeX) / dx;
            if (t < 0.95D) {
                return null;
            }
            hitLateral = eyeZ + dz * t;
            hitY = eyeY + dy * t;
        }
        return new PortalProjection(hitLateral, hitY);
    }

    private void addPortalOwnedLocalEdgeMask(String sourceDimension,
                                             PortalSurface portal,
                                             TargetPortalSurface targetPortal,
                                             Pos targetCenter,
                                             int targetCenterLateral,
                                             Direction lateral,
                                             Direction normal,
                                             Pos playerPosition,
                                             List<BlockPos> local,
                                             List<BlockPos> target,
                                             List<Integer> depths,
                                             Set<BlockPos> airOnly,
                                             Set<BlockPos> maskOnly,
                                             Set<BlockPos> targetFillMask,
                                             Set<BlockPos> seenLocal) {
        if (!config.portalPreviewLocalEdgeMaskEnabled || portal == null || targetCenter == null || normal == null) {
            return;
        }

        int lateralBlocks = Math.max(0, config.portalPreviewLocalEdgeMaskLateralBlocks);
        int verticalBlocks = Math.max(0, config.portalPreviewLocalEdgeMaskVerticalBlocks);
        int depthLayers = Math.max(0, config.portalPreviewLocalEdgeMaskDepthBlocks);
        if (lateralBlocks <= 0 && verticalBlocks <= 0) {
            return;
        }

        String dimension = MeshDimension.normalize(sourceDimension);
        // This is a source-hide layer, not a target-render layer. Start behind
        // the portal plane; same-plane side blocks are outside the aperture and
        // must remain source-world blocks beside the frame.
        for (int localDepth = 1; localDepth <= Math.max(1, depthLayers); localDepth++) {
            int targetDepth = Math.max(1, localDepth);
            for (int y = portal.minY() - verticalBlocks; y <= portal.maxY() + verticalBlocks; y++) {
                for (int portalLateral = portal.minLateral() - lateralBlocks;
                     portalLateral <= portal.maxLateral() + lateralBlocks;
                     portalLateral++) {
                    boolean insideAperture = portalLateral >= portal.minLateral()
                            && portalLateral <= portal.maxLateral()
                            && y >= portal.minY()
                            && y <= portal.maxY();
                    if (insideAperture && localDepth == 0) {
                        continue;
                    }

                    BlockPos localPos = localBlockForPortalCoordinate(portal, portalLateral, y, normal, localDepth);
                    if (seenLocal.contains(localPos)) {
                        continue;
                    }

                    Block real = realBlock(dimension, localPos.x(), localPos.y(), localPos.z());
                    if (config.portalPreviewLocalEdgeMaskPreserveFrameBlocks && isPortalFrameBlock(real)) {
                        continue;
                    }

                    if (!isPortalOwnedLocalEdgeMaskCandidate(portal, playerPosition, localPos, localDepth)) {
                        continue;
                    }

                    addPreviewPairForPortalCoordinate(portal, targetPortal, targetCenter, targetCenterLateral,
                            portalLateral, y, lateral, normal, localDepth, targetDepth, false, true, false, local, target, depths, airOnly, maskOnly, targetFillMask, seenLocal);
                }
            }
        }
    }

    private boolean isPortalOwnedLocalEdgeMaskCandidate(PortalSurface portal,
                                                        Pos playerPosition,
                                                        BlockPos localPos,
                                                        int localDepth) {
        if (portal == null || playerPosition == null || localPos == null) {
            return false;
        }

        double guardMargin = Math.max(0.0D, Math.min(3.0D, config.portalPreviewLocalEdgeMaskApertureMarginBlocks));
        if (localDepth <= 0) {
            // Same-plane source blocks cannot be tested with the ordinary ray-to-
            // aperture helper because their tested point lies exactly on the portal
            // plane (t == 1.0). Treat the portal aperture as owning a small guard
            // band on that plane instead. This hides source bookshelves/glowstone
            // that are visually inside the framed portal view, while frame blocks
            // are still preserved before this method is called.
            double lateralCoord = portal.axis() == Axis.X ? localPos.x() + 0.5D : localPos.z() + 0.5D;
            double y = localPos.y() + 0.5D;
            PortalProjection projection = new PortalProjection(lateralCoord, y);
            return isProjectionInsideAperture(portal, projection, guardMargin, guardMargin);
        }

        double edgeInset = Math.max(0.0D, Math.min(0.35D, config.portalPreviewApertureEdgeInsetBlocks * 0.5D));
        double minX = localPos.x() + edgeInset;
        double maxX = localPos.x() + 1.0D - edgeInset;
        double minY = localPos.y() + edgeInset;
        double maxY = localPos.y() + 1.0D - edgeInset;
        double minZ = localPos.z() + edgeInset;
        double maxZ = localPos.z() + 1.0D - edgeInset;
        double lateralMargin = Math.max(Math.max(0.0D, config.portalPreviewRayMarginBlocks), guardMargin);
        double verticalMargin = Math.max(previewApertureVerticalMargin(), guardMargin);
        return isAnyPreviewSampleInsidePortalAperture(portal, playerPosition,
                minX, maxX, minY, maxY, minZ, maxZ, lateralMargin, verticalMargin);
    }

    private boolean isPortalFrameBlock(Block block) {
        if (block == null || block.key() == null) {
            return false;
        }
        String key = block.key().asString();
        return "minecraft:obsidian".equals(key) || "minecraft:crying_obsidian".equals(key);
    }

    private int previewDepthForPlayer(PortalSurface portal, Pos playerPosition) {
        int maxDepth = Math.max(1, config.portalPreviewDepthBlocks);
        if (!config.portalPreviewStagedDepthEnabled) {
            return maxDepth;
        }
        int outsideDepth = Math.max(1, Math.min(maxDepth, config.portalPreviewOutsideDepthBlocks));
        double distance = signedDistanceToPortalPlane(portal, playerPosition);
        double absDistance = Math.abs(distance);
        if (absDistance <= Math.max(0.05D, config.portalPreviewFullDepthDistanceBlocks)) {
            return maxDepth;
        }
        double start = Math.max(config.portalPreviewFullDepthDistanceBlocks + 0.05D, config.portalPreviewRampStartDistanceBlocks);
        if (absDistance >= start) {
            return outsideDepth;
        }
        double progress = 1.0D - ((absDistance - config.portalPreviewFullDepthDistanceBlocks) / (start - config.portalPreviewFullDepthDistanceBlocks));
        int extra = (int) Math.ceil((maxDepth - outsideDepth) * Math.max(0.0D, Math.min(1.0D, progress)));
        return Math.max(outsideDepth, Math.min(maxDepth, outsideDepth + extra));
    }

    private int previewEntryGhostDepthForPlayer(PortalSurface portal, Pos playerPosition) {
        if (!config.portalPreviewEntryGhostEnabled) {
            return 0;
        }
        int maxDepth = Math.max(0, config.portalPreviewEntryGhostDepthBlocks);
        if (maxDepth <= 0) {
            return 0;
        }

        double absDistance = Math.abs(signedDistanceToPortalPlane(portal, playerPosition));
        double fullDistance = Math.max(0.05D, config.portalPreviewEntryGhostFullDistanceBlocks);
        double startDistance = Math.max(fullDistance + 0.05D, config.portalPreviewEntryGhostRampStartDistanceBlocks);
        if (absDistance <= fullDistance) {
            return maxDepth;
        }
        if (absDistance >= startDistance) {
            return 0;
        }

        double progress = 1.0D - ((absDistance - fullDistance) / (startDistance - fullDistance));
        return Math.max(0, Math.min(maxDepth, (int) Math.ceil(maxDepth * Math.max(0.0D, Math.min(1.0D, progress)))));
    }

    private double previewRangeProgressForPlayer(PortalSurface portal, Pos playerPosition) {
        if (!config.portalPreviewStagedDepthEnabled) {
            return 1.0D;
        }
        double absDistance = Math.abs(signedDistanceToPortalPlane(portal, playerPosition));
        double fullRangeDistance = Math.max(0.05D, config.portalPreviewFullRangeDistanceBlocks);
        double start = Math.max(fullRangeDistance + 0.05D, config.portalPreviewRampStartDistanceBlocks);
        if (absDistance <= fullRangeDistance) {
            return 1.0D;
        }
        if (absDistance >= start) {
            return 0.0D;
        }
        return Math.max(0.0D, Math.min(1.0D, 1.0D - ((absDistance - fullRangeDistance) / (start - fullRangeDistance))));
    }

    private int previewExpansionForStage(int configuredExpansion, double progress) {
        int max = Math.max(0, configuredExpansion);
        if (max <= 0) {
            return 0;
        }
        if (progress >= 0.999D) {
            return max;
        }
        if (progress <= 0.001D) {
            return 0;
        }
        return Math.max(0, Math.min(max, (int) Math.ceil(max * progress)));
    }

    private int previewExpansionAtDepth(int maxExpansion, int depth, int maxDepth) {
        int max = Math.max(0, maxExpansion);
        if (max <= 0 || depth <= 1 || maxDepth <= 1) {
            return 0;
        }

        // Keep the very first layer aperture-tight so distant views do not paste
        // side blocks around the obsidian frame, but expand much sooner than the
        // full preview depth. The old linear-to-maxDepth ramp meant floor/walls
        // only appeared near the final layers, so the view looked like a long flat
        // front plane instead of a space with sides and a floor.
        int rampDepth = Math.min(maxDepth, Math.max(3, Math.min(8, Math.max(max + 1, maxDepth / 3))));
        if (depth >= rampDepth) {
            return max;
        }
        double progress = (double) (depth - 1) / (double) Math.max(1, rampDepth - 1);
        return Math.max(0, Math.min(max, (int) Math.ceil(max * progress)));
    }

    private int previewFloorExpansionAtDepth(int depth) {
        int max = Math.max(0, config.portalPreviewFloorVisibleBelowApertureBlocks);
        if (max <= 0) {
            return 0;
        }
        int startDepth = Math.max(1, config.portalPreviewFloorVisibleStartDepthBlocks);
        if (depth < startDepth) {
            return 0;
        }
        // Floor visibility is different from side/ceiling context: a convincing
        // portal window needs the first target floor strip to appear immediately
        // below the aperture, while still using the eye/aperture stencil to stop
        // it leaking onto the source-side floor.
        return max;
    }

    private int previewSideExpansionAtDepth(int depth, double rangeProgress) {
        int max = Math.max(0, config.portalPreviewSideVisibleOutsideApertureBlocks);
        if (max <= 0) {
            return 0;
        }
        int startDepth = Math.max(1, config.portalPreviewSideVisibleStartDepthBlocks);
        if (depth < startDepth) {
            return 0;
        }
        // Side-wall visibility should still obey the staged distance model. From a
        // distance the portal remains mostly aperture-only; close to/inside the
        // frame, side faces can be replaced with the target world's corresponding
        // side-wall blocks instead of leaving source bookshelves/walls in view.
        return previewExpansionForStage(max, rangeProgress);
    }
    private int previewFrustumSideCandidateExpansionAtDepth(PortalSurface portal, Pos playerPosition, int depth, double rangeProgress) {
        if (!config.portalPreviewFrustumSideCandidateExpansionEnabled || portal == null || playerPosition == null || depth <= 0) {
            return 0;
        }
        if (!isPortalPreviewSideMaskCleanupAllowed(portal, playerPosition)) {
            return 0;
        }

        int max = Math.max(0, config.portalPreviewFrustumSideCandidateMaxBlocks);
        if (max <= 0 || rangeProgress <= 0.001D) {
            return 0;
        }

        // This is only a candidate-volume expansion. The actual target block still
        // has to pass the portal aperture/face stencil before it is painted. The
        // purpose is to stop near-camera side-wall blocks from being missing simply
        // because the rectangular candidate prism was too narrow. A real portal
        // view widens as the eye gets closer to the aperture: the width at depth d
        // behind the portal grows by roughly d / eyeDistance.
        double eyeDistance = Math.max(0.35D, Math.abs(signedDistanceToPortalPlane(portal, playerPosition)));
        double apertureWidth = Math.max(1.0D, (portal.maxLateral() + 1.0D) - portal.minLateral());
        double halfAperture = apertureWidth * 0.5D;
        double margin = Math.max(0.0D, config.portalPreviewFrustumSideCandidateMarginBlocks);
        double rawExtra = (halfAperture * ((double) depth / eyeDistance)) + margin;
        int stagedExtra = (int) Math.ceil(rawExtra * Math.max(0.0D, Math.min(1.0D, rangeProgress)));
        return Math.max(0, Math.min(max, stagedExtra));
    }


    private boolean shouldSuppressPortalSurface(double rangeProgress) {
        if (!config.portalPreviewSuppressSurfaceOnlyAtFullRange) {
            return true;
        }
        return rangeProgress >= 0.999D;
    }

    private boolean shouldUseApertureClipForStage(double rangeProgress) {
        if (config.portalPreviewClipBlocksToEyeAperture) {
            return true;
        }
        return config.portalPreviewDistanceApertureClipEnabled && rangeProgress < 0.999D;
    }

    private double signedDistanceToPortalPlane(PortalSurface portal, Pos playerPosition) {
        if (portal.axis() == Axis.X) {
            return playerPosition.z() - (portal.centerZ() + 0.5D);
        }
        return playerPosition.x() - (portal.centerX() + 0.5D);
    }

    private boolean isEntryGhostBlockVisibleFromPlayer(PortalSurface portal,
                                                       Pos playerPosition,
                                                       Direction normal,
                                                       BlockPos localPos) {
        if (portal == null || playerPosition == null || normal == null || localPos == null) {
            return false;
        }

        double plane = portal.axis() == Axis.X ? portal.centerZ() + 0.5D : portal.centerX() + 0.5D;
        double playerAxis = portal.axis() == Axis.X ? playerPosition.z() : playerPosition.x();
        double blockAxis = portal.axis() == Axis.X ? localPos.z() + 0.5D : localPos.x() + 0.5D;
        int normalSign = portal.axis() == Axis.X ? normal.dz() : normal.dx();
        if (normalSign == 0) {
            return false;
        }

        double playerDistanceAlongNormal = (playerAxis - plane) * normalSign;
        double blockDistanceAlongNormal = (blockAxis - plane) * normalSign;

        // Entry ghosting is only for the source/approach side of the currently
        // viewed portal face. Once the player has crossed the plane, the old
        // source-side approach slab must disappear instead of following the
        // player as a ghost wall behind the camera.
        if (playerDistanceAlongNormal >= -0.05D) {
            return false;
        }

        // Candidate entry blocks use negative local depths. Keep only the blocks
        // that are strictly between the player's current body position and the
        // portal plane. This keeps the source-side approach area portal-local
        // instead of letting the configured ghost depth extend through/behind the
        // player.
        if (blockDistanceAlongNormal >= -0.05D) {
            return false;
        }

        // Keep a small clear zone around the player's own body/camera. Without
        // this, the block the player is standing on or brushing against can become
        // a target-world block and the view looks like the world splits under/around
        // the player instead of only the approach path toward the portal changing.
        if (blockDistanceAlongNormal <= playerDistanceAlongNormal + 0.60D) {
            return false;
        }

        // The source-side approach ghost is not a real shader volume; it is still
        // fake block changes. Therefore it must also be clipped against the current
        // camera direction. If the player turns around, blocks that are physically
        // between the player and the portal are now behind the camera and must be
        // restored instead of remaining visible as target-world blocks behind them.
        LookVector look = lookVector(playerPosition);
        double eyeX = playerPosition.x();
        double eyeY = playerPosition.y() + 1.62D;
        double eyeZ = playerPosition.z();
        double vx = localPos.x() + 0.5D - eyeX;
        double vy = localPos.y() + 0.5D - eyeY;
        double vz = localPos.z() + 0.5D - eyeZ;
        double dot = vx * look.x() + vy * look.y() + vz * look.z();
        if (dot <= 0.05D) {
            return false;
        }

        // Finally, the block must live inside the cone/swept volume from the eye
        // toward the actual portal aperture. A rectangular slab in front of the
        // player is what made the scene split into source-world and target-world
        // halves. If extending the eye->block ray forward to the portal plane does
        // not land in the portal opening, do not ghost this source-side block.
        return isEntryGhostProjectedThroughPortalAperture(portal, playerPosition, localPos);
    }

    private boolean isPlayerOnSourceSideOfPortal(PortalSurface portal, Pos playerPosition, Direction normal) {
        if (portal == null || playerPosition == null || normal == null) {
            return false;
        }
        int normalSign = portal.axis() == Axis.X ? normal.dz() : normal.dx();
        if (normalSign == 0) {
            return false;
        }
        return signedDistanceToPortalPlane(portal, playerPosition) * normalSign < -0.05D;
    }

    private boolean isEntryGhostProjectedThroughPortalAperture(PortalSurface portal,
                                                              Pos playerPosition,
                                                              BlockPos localPos) {
        if (portal == null || playerPosition == null || localPos == null) {
            return false;
        }

        double eyeX = playerPosition.x();
        double eyeY = playerPosition.y() + 1.62D;
        double eyeZ = playerPosition.z();
        double blockX = localPos.x() + 0.5D;
        double blockY = localPos.y() + 0.5D;
        double blockZ = localPos.z() + 0.5D;

        double t;
        double hitLateral;
        double hitY;
        if (portal.axis() == Axis.X) {
            double dz = blockZ - eyeZ;
            if (Math.abs(dz) < 1.0E-6D) {
                return false;
            }
            double planeZ = portal.centerZ() + 0.5D;
            t = (planeZ - eyeZ) / dz;
            if (t <= 1.0D) {
                return false;
            }
            hitLateral = eyeX + (blockX - eyeX) * t;
            hitY = eyeY + (blockY - eyeY) * t;
        } else {
            double dx = blockX - eyeX;
            if (Math.abs(dx) < 1.0E-6D) {
                return false;
            }
            double planeX = portal.centerX() + 0.5D;
            t = (planeX - eyeX) / dx;
            if (t <= 1.0D) {
                return false;
            }
            hitLateral = eyeZ + (blockZ - eyeZ) * t;
            hitY = eyeY + (blockY - eyeY) * t;
        }

        double lateralMargin = Math.max(0.0D, Math.min(0.75D, config.portalPreviewRayMarginBlocks + 0.35D));
        double minLateral = portal.minLateral() - lateralMargin;
        double maxLateral = portal.maxLateral() + 1.0D + lateralMargin;
        if (hitLateral < minLateral || hitLateral > maxLateral) {
            return false;
        }

        // Allow a little below the aperture so the entry floor can ghost when the
        // player is very close/looking down, but keep it tight enough to avoid a
        // broad target-world slab across the whole local floor.
        double verticalMargin = Math.max(0.5D, Math.min(1.25D, config.portalPreviewRayMarginBlocks + 0.85D));
        double minY = portal.minY() - verticalMargin;
        double maxY = portal.maxY() + 1.0D + verticalMargin;
        return hitY >= minY && hitY <= maxY;
    }


    /**
     * Per-block portal-window clipping.
     *
     * The preview blocks are still normal client-side fake blocks. Without clipping,
     * blocks drawn behind the portal can be seen from the side/back of the frame,
     * which makes the illusion look like copied blocks pasted around the portal.
     * Only render a fake block when the line from the player's eye to that block's
     * center passes through the actual connected nether-portal rectangle.
     */
    private boolean isPreviewBlockVisibleThroughPortalAperture(PortalSurface portal, Pos playerPosition, BlockPos localPos) {
        if (!config.portalPreviewRequireFullBlockApertureFit) {
            return isPreviewBlockCenterVisibleThroughPortalAperture(portal, playerPosition, localPos);
        }

        // Do not require the block center to pass the aperture before running the
        // body/face stencil. Floor and side-wall blocks that are legitimately
        // visible through the portal often have their centers outside the raw
        // rectangle; their visible face is what should be clipped, not the whole
        // cube center. Requiring the center first left source-side bookshelves and
        // edge blocks visible inside the frame.
        return isPreviewBlockBodyInsidePortalAperture(portal, playerPosition, localPos);
    }

    private boolean isPreviewBlockInteriorEdgeMaskCandidate(PortalSurface portal, Pos playerPosition, BlockPos localPos, int depth) {
        if (!config.portalPreviewInteriorEdgeMaskEnabled || portal == null || playerPosition == null || localPos == null) {
            return false;
        }

        int maxDepth = Math.max(0, config.portalPreviewInteriorEdgeMaskMaxDepthBlocks);
        if (maxDepth > 0 && depth > maxDepth) {
            return false;
        }

        // This is intentionally mask-only. It exists to remove source-world blocks
        // that are visible through the *inside* edge of the portal aperture when the
        // stricter target stencil rejects the matching target cube/face. It must not
        // paint target-world blocks and it must not use a large lateral margin; otherwise
        // target/source changes leak beside the physical obsidian frame.
        double edgeInset = Math.max(0.0D, Math.min(0.30D, config.portalPreviewApertureEdgeInsetBlocks * 0.5D));
        double minX = localPos.x() + edgeInset;
        double maxX = localPos.x() + 1.0D - edgeInset;
        double minY = localPos.y() + edgeInset;
        double maxY = localPos.y() + 1.0D - edgeInset;
        double minZ = localPos.z() + edgeInset;
        double maxZ = localPos.z() + 1.0D - edgeInset;

        int lateralCoord = portal.axis() == Axis.X ? localPos.x() : localPos.z();
        if (isPreviewSideInteriorBandMaskCandidate(portal, playerPosition, localPos,
                minX, maxX, minY, maxY, minZ, maxZ, lateralCoord)) {
            return true;
        }

        double lateralMargin = Math.max(0.0D, Math.min(0.25D, config.portalPreviewInteriorEdgeMaskLateralMarginBlocks));
        double verticalMargin = Math.max(previewApertureVerticalMargin(),
                Math.max(0.0D, Math.min(2.5D, config.portalPreviewInteriorEdgeMaskVerticalMarginBlocks)));
        return isAnyPreviewSampleInsidePortalAperture(portal, playerPosition,
                minX, maxX, minY, maxY, minZ, maxZ, lateralMargin, verticalMargin);
    }

    private boolean isPreviewSideInteriorBandMaskCandidate(PortalSurface portal,
                                                           Pos playerPosition,
                                                           BlockPos localPos,
                                                           double minX,
                                                           double maxX,
                                                           double minY,
                                                           double maxY,
                                                           double minZ,
                                                           double maxZ,
                                                           int lateralCoord) {
        if (!config.portalPreviewSideInteriorBandEnabled || portal == null || playerPosition == null || localPos == null) {
            return false;
        }
        if (!isPortalPreviewSideMaskCleanupAllowed(portal, playerPosition)) {
            return false;
        }

        int band = Math.max(0, config.portalPreviewSideInteriorBandLateralBlocks);
        if (band <= 0) {
            return false;
        }

        boolean lowSide;
        int distanceFromAperture;
        if (lateralCoord < portal.minLateral()) {
            lowSide = true;
            distanceFromAperture = portal.minLateral() - lateralCoord;
        } else if (lateralCoord > portal.maxLateral()) {
            lowSide = false;
            distanceFromAperture = lateralCoord - portal.maxLateral();
        } else {
            return false;
        }
        if (distanceFromAperture <= 0 || distanceFromAperture > band) {
            return false;
        }

        // Keep this as a portal-local side edge band. It may own the vertical
        // strip immediately inside the aperture edge, but it must not become a
        // broad source-side overdraw layer. Floor is handled by the separate
        // floor face stencil, which is already behaving well.
        double verticalGuard = Math.max(0.0D, Math.min(1.5D, config.portalPreviewSideInteriorBandVerticalMarginBlocks));
        if (localPos.y() + 1.0D < portal.minY() - verticalGuard || localPos.y() > portal.maxY() + verticalGuard) {
            return false;
        }

        // This band can enable target-fill masking for side edge coordinates.
        // Use the wide configured aperture margin only as a cleanup hint; target
        // fill itself must still pass the hard source-aperture stencil so blocks
        // outside the obsidian frame cannot render around the frame edge.
        if (!isPortalLocalSideCandidateStrictlyVisibleThroughAperture(portal, playerPosition, localPos, lowSide)) {
            return false;
        }

        double lateralMargin = Math.max(previewSideFaceApertureMargin(0.0D),
                Math.max(0.0D, Math.min(1.5D, config.portalPreviewSideInteriorBandApertureMarginBlocks)));
        double verticalMargin = Math.max(previewApertureVerticalMargin(), verticalGuard);
        if (portal.axis() == Axis.X) {
            double faceX = lowSide ? maxX : minX;
            return isPreviewXFacePartiallyInsidePortalAperture(portal, playerPosition, faceX, minY, maxY, minZ, maxZ,
                    lateralMargin, verticalMargin);
        }
        double faceZ = lowSide ? maxZ : minZ;
        return isPreviewZFacePartiallyInsidePortalAperture(portal, playerPosition, minX, maxX, minY, maxY, faceZ,
                lateralMargin, verticalMargin);
    }

    private boolean isPreviewBlockPredictivelyOwnedByPortalView(PortalSurface portal, Pos playerPosition, BlockPos localPos, int depth) {
        if (!config.portalPreviewPredictiveOverdrawEnabled || portal == null || playerPosition == null || localPos == null) {
            return false;
        }

        int maxDepth = Math.max(0, config.portalPreviewPredictiveOverdrawMaxDepthBlocks);
        if (maxDepth > 0 && depth > maxDepth) {
            return false;
        }

        // A vanilla client has no real portal stencil. If the exact block/face
        // test rejects a target-side block at the aperture edge, the real
        // source-world block behind that pixel can remain visible. Predictive
        // ownership deliberately overdraws a small guard band: if any meaningful
        // point of the candidate block projects through the portal rectangle with
        // this larger margin, that local block coordinate belongs to the portal
        // view. The sampled target block may be AIR; sending AIR is intentional
        // because source-world bookshelves/glowstone should disappear when the
        // target side has nothing there.
        double edgeInset = Math.max(0.0D, Math.min(0.40D, config.portalPreviewApertureEdgeInsetBlocks * 0.5D));
        double minX = localPos.x() + edgeInset;
        double maxX = localPos.x() + 1.0D - edgeInset;
        double minY = localPos.y() + edgeInset;
        double maxY = localPos.y() + 1.0D - edgeInset;
        double minZ = localPos.z() + edgeInset;
        double maxZ = localPos.z() + 1.0D - edgeInset;
        double lateralMargin = Math.max(Math.max(0.0D, config.portalPreviewRayMarginBlocks),
                Math.max(0.0D, config.portalPreviewPredictiveOverdrawLateralMarginBlocks));
        double verticalMargin = Math.max(previewApertureVerticalMargin(),
                Math.max(0.0D, config.portalPreviewPredictiveOverdrawVerticalMarginBlocks));

        return isAnyPreviewSampleInsidePortalAperture(portal, playerPosition,
                minX, maxX, minY, maxY, minZ, maxZ, lateralMargin, verticalMargin);
    }

    private boolean isAnyPreviewSampleInsidePortalAperture(PortalSurface portal,
                                                            Pos playerPosition,
                                                            double minX,
                                                            double maxX,
                                                            double minY,
                                                            double maxY,
                                                            double minZ,
                                                            double maxZ,
                                                            double lateralMargin,
                                                            double verticalMargin) {
        double centerX = (minX + maxX) * 0.5D;
        double centerY = (minY + maxY) * 0.5D;
        double centerZ = (minZ + maxZ) * 0.5D;

        if (isPreviewSampleInsidePortalAperture(portal, playerPosition, centerX, centerY, centerZ, lateralMargin, verticalMargin)) {
            return true;
        }

        // Face centers catch most partial-face cases without exploding the preview
        // volume far outside the frame. Corners are checked after that as the
        // final guard band for grazing-angle edge leaks.
        if (isPreviewSampleInsidePortalAperture(portal, playerPosition, minX, centerY, centerZ, lateralMargin, verticalMargin)) return true;
        if (isPreviewSampleInsidePortalAperture(portal, playerPosition, maxX, centerY, centerZ, lateralMargin, verticalMargin)) return true;
        if (isPreviewSampleInsidePortalAperture(portal, playerPosition, centerX, minY, centerZ, lateralMargin, verticalMargin)) return true;
        if (isPreviewSampleInsidePortalAperture(portal, playerPosition, centerX, maxY, centerZ, lateralMargin, verticalMargin)) return true;
        if (isPreviewSampleInsidePortalAperture(portal, playerPosition, centerX, centerY, minZ, lateralMargin, verticalMargin)) return true;
        if (isPreviewSampleInsidePortalAperture(portal, playerPosition, centerX, centerY, maxZ, lateralMargin, verticalMargin)) return true;

        double[] xs = new double[] { minX, maxX };
        double[] ys = new double[] { minY, maxY };
        double[] zs = new double[] { minZ, maxZ };
        for (double x : xs) {
            for (double y : ys) {
                for (double z : zs) {
                    if (isPreviewSampleInsidePortalAperture(portal, playerPosition, x, y, z, lateralMargin, verticalMargin)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private boolean isPreviewSampleInsidePortalAperture(PortalSurface portal,
                                                        Pos playerPosition,
                                                        double x,
                                                        double y,
                                                        double z,
                                                        double lateralMargin,
                                                        double verticalMargin) {
        PortalProjection projection = projectPointToPortalAperture(portal, playerPosition, x, y, z);
        return projection != null && isProjectionInsideAperture(portal, projection, lateralMargin, verticalMargin);
    }

    private boolean isPreviewBlockCenterVisibleThroughPortalAperture(PortalSurface portal, Pos playerPosition, BlockPos localPos) {
        PortalProjection projection = projectPointToPortalAperture(portal, playerPosition,
                localPos.x() + 0.5D, localPos.y() + 0.5D, localPos.z() + 0.5D);
        double lateralMargin = Math.max(0.0D, config.portalPreviewRayMarginBlocks);
        double verticalMargin = previewApertureVerticalMargin();
        return projection != null && isProjectionInsideAperture(portal, projection, lateralMargin, verticalMargin);
    }

    private boolean isPreviewBlockBodyInsidePortalAperture(PortalSurface portal, Pos playerPosition, BlockPos localPos) {
        // Fake preview blocks are real cube meshes sent to the client; there is no
        // vanilla stencil mask. If only a block's center projects through the
        // aperture, the rest of the cube can stick out around the obsidian frame.
        // Require a shrunken block body to fit inside the portal rectangle at the
        // portal plane. This is the server-side approximation of an immersive
        // portal frame clip.
        //
        // Floor/ceiling blocks need a slightly different rule. A target floor block
        // is naturally below the vanilla nether_portal aperture, so requiring the
        // lower corners of the full cube to fit through the portal rectangle clips
        // the floor away and makes the preview look like a flat wall. For blocks
        // wholly below the aperture, require the top face to project through the
        // frame; for blocks wholly above it, require the bottom face. Middle blocks
        // still use the full shrunken cube so side leakage around the obsidian frame
        // remains strict.
        double edgeInset = Math.max(0.0D, Math.min(0.45D, config.portalPreviewApertureEdgeInsetBlocks));
        double minX = localPos.x() + edgeInset;
        double maxX = localPos.x() + 1.0D - edgeInset;
        double minY = localPos.y() + edgeInset;
        double maxY = localPos.y() + 1.0D - edgeInset;
        double minZ = localPos.z() + edgeInset;
        double maxZ = localPos.z() + 1.0D - edgeInset;
        double lateralMargin = Math.max(0.0D, config.portalPreviewRayMarginBlocks);
        double verticalMargin = previewApertureVerticalMargin();

        if (localPos.y() < portal.minY()) {
            double floorFaceMargin = previewApertureFloorCeilingMargin(verticalMargin);
            return isPreviewFaceInsidePortalAperture(portal, playerPosition, minX, maxX, maxY, minZ, maxZ,
                    lateralMargin, floorFaceMargin);
        }
        if (localPos.y() > portal.maxY()) {
            double ceilingFaceMargin = previewApertureFloorCeilingMargin(verticalMargin);
            return isPreviewFaceInsidePortalAperture(portal, playerPosition, minX, maxX, minY, minZ, maxZ,
                    lateralMargin, ceilingFaceMargin);
        }

        int lateralCoord = portal.axis() == Axis.X ? localPos.x() : localPos.z();
        if (lateralCoord < portal.minLateral()) {
            return isPreviewSideFaceInsidePortalAperture(portal, playerPosition, minX, maxX, minY, maxY, minZ, maxZ,
                    true, lateralMargin, verticalMargin)
                    || isPreviewSideBlockInsidePortalFrustum(portal, playerPosition, localPos,
                    minX, maxX, minY, maxY, minZ, maxZ, lateralMargin, verticalMargin);
        }
        if (lateralCoord > portal.maxLateral()) {
            return isPreviewSideFaceInsidePortalAperture(portal, playerPosition, minX, maxX, minY, maxY, minZ, maxZ,
                    false, lateralMargin, verticalMargin)
                    || isPreviewSideBlockInsidePortalFrustum(portal, playerPosition, localPos,
                    minX, maxX, minY, maxY, minZ, maxZ, lateralMargin, verticalMargin);
        }

        return isPreviewCubeInsidePortalAperture(portal, playerPosition, minX, maxX, minY, maxY, minZ, maxZ,
                lateralMargin, verticalMargin);
    }

    private boolean isPreviewSideBlockInsidePortalFrustum(PortalSurface portal,
                                                           Pos playerPosition,
                                                           BlockPos localPos,
                                                           double minX,
                                                           double maxX,
                                                           double minY,
                                                           double maxY,
                                                           double minZ,
                                                           double maxZ,
                                                           double baseLateralMargin,
                                                           double baseVerticalMargin) {
        if (!config.portalPreviewSideFrustumStencilEnabled || portal == null || playerPosition == null || localPos == null) {
            return false;
        }
        if (!isPortalPreviewSideMaskCleanupAllowed(portal, playerPosition)) {
            return false;
        }

        Direction normal = previewNormalBehindPortal(portal, playerPosition);
        int normalSign = portal.axis() == Axis.X ? normal.dz() : normal.dx();
        if (normalSign == 0) {
            return false;
        }

        double plane = portal.axis() == Axis.X ? portal.centerZ() + 0.5D : portal.centerX() + 0.5D;
        double minDepthAxis = portal.axis() == Axis.X ? minZ : minX;
        double maxDepthAxis = portal.axis() == Axis.X ? maxZ : maxX;
        double blockDepthA = (minDepthAxis - plane) * normalSign;
        double blockDepthB = (maxDepthAxis - plane) * normalSign;
        double blockDepthMax = Math.max(blockDepthA, blockDepthB);
        if (blockDepthMax <= 0.02D) {
            return false;
        }

        // Previous side-frustum handling only compared the block AABB against a
        // widened frustum rectangle at this depth. That made side blocks pop in
        // when the camera moved close to the frame, even if the actual ray from
        // the eye to the rendered face would pass through obsidian/frame space.
        // Keep the candidate expansion, but accept a side block only when sampled
        // points on its real cube surface project through the source portal
        // aperture. This lets the visible side context grow naturally as the
        // player approaches while preventing target blocks from leaking around
        // the physical frame.
        double lateralMargin = Math.max(Math.max(0.0D, baseLateralMargin), Math.max(0.0D, config.portalPreviewSideFrustumLateralMarginBlocks));
        double verticalMargin = Math.max(Math.max(0.0D, baseVerticalMargin), Math.max(0.0D, config.portalPreviewSideFrustumVerticalMarginBlocks));
        return isPreviewAabbSurfaceVisibleThroughPortalAperture(portal, playerPosition,
                minX, maxX, minY, maxY, minZ, maxZ, lateralMargin, verticalMargin);
    }

    private boolean isPreviewAabbSurfaceVisibleThroughPortalAperture(PortalSurface portal,
                                                                     Pos playerPosition,
                                                                     double minX,
                                                                     double maxX,
                                                                     double minY,
                                                                     double maxY,
                                                                     double minZ,
                                                                     double maxZ,
                                                                     double lateralMargin,
                                                                     double verticalMargin) {
        int samples = Math.max(2, Math.min(9, config.portalPreviewEdgeFaceSampleGrid));
        for (int i = 0; i < samples; i++) {
            double x = lerp(minX, maxX, sampleFraction(i, samples));
            double y = lerp(minY, maxY, sampleFraction(i, samples));
            double z = lerp(minZ, maxZ, sampleFraction(i, samples));

            if (isPreviewSampleInsidePortalAperture(portal, playerPosition, minX, y, z, lateralMargin, verticalMargin)) return true;
            if (isPreviewSampleInsidePortalAperture(portal, playerPosition, maxX, y, z, lateralMargin, verticalMargin)) return true;
            if (isPreviewSampleInsidePortalAperture(portal, playerPosition, x, minY, z, lateralMargin, verticalMargin)) return true;
            if (isPreviewSampleInsidePortalAperture(portal, playerPosition, x, maxY, z, lateralMargin, verticalMargin)) return true;
            if (isPreviewSampleInsidePortalAperture(portal, playerPosition, x, y, minZ, lateralMargin, verticalMargin)) return true;
            if (isPreviewSampleInsidePortalAperture(portal, playerPosition, x, y, maxZ, lateralMargin, verticalMargin)) return true;
        }
        return false;
    }

    private boolean rangesOverlap(double aMin, double aMax, double bMin, double bMax) {
        return aMax >= bMin && bMax >= aMin;
    }

    private boolean isPreviewCubeInsidePortalAperture(PortalSurface portal,
                                                       Pos playerPosition,
                                                       double minX,
                                                       double maxX,
                                                       double minY,
                                                       double maxY,
                                                       double minZ,
                                                       double maxZ,
                                                       double lateralMargin,
                                                       double verticalMargin) {
        double[] xs = new double[] { minX, maxX };
        double[] ys = new double[] { minY, maxY };
        double[] zs = new double[] { minZ, maxZ };
        for (double x : xs) {
            for (double y : ys) {
                for (double z : zs) {
                    PortalProjection projection = projectPointToPortalAperture(portal, playerPosition, x, y, z);
                    if (projection == null || !isProjectionInsideAperture(portal, projection, lateralMargin, verticalMargin)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private boolean isPreviewFaceInsidePortalAperture(PortalSurface portal,
                                                       Pos playerPosition,
                                                       double minX,
                                                       double maxX,
                                                       double y,
                                                       double minZ,
                                                       double maxZ,
                                                       double lateralMargin,
                                                       double verticalMargin) {
        // Floor/ceiling preview blocks are visible as faces, not as full cubes.
        // Requiring every corner of the face to fit through the aperture clips the
        // destination floor away at the lower portal edge and leaves source smooth
        // stone visible. Use a portal-local sample grid over the visible face and
        // accept the block when any sampled point genuinely projects through the
        // portal rectangle. This preserves real target depth because it still uses
        // the block's own mapped target coordinate; it does not ray-march deeper
        // or pull later target blocks forward.
        return isPreviewFaceGridInsidePortalAperture(portal, playerPosition,
                minX, maxX, y, y, minZ, maxZ, lateralMargin, verticalMargin);
    }

    private boolean isPreviewSideFaceInsidePortalAperture(PortalSurface portal,
                                                          Pos playerPosition,
                                                          double minX,
                                                          double maxX,
                                                          double minY,
                                                          double maxY,
                                                          double minZ,
                                                          double maxZ,
                                                          boolean lowSide,
                                                          double lateralMargin,
                                                          double verticalMargin) {
        // Side-wall blocks immediately outside the portal aperture should be
        // accepted based on the *part of their inner visible face* that is seen
        // through the frame. Requiring every face corner to fit kept source-only
        // edge blocks (bookshelves/glowstone walls in the test room) visible
        // because their centers/corners sit outside the rectangle even though a
        // visible slice is inside the portal window.
        double sideLateralMargin = previewSideFaceApertureMargin(lateralMargin);
        if (portal.axis() == Axis.X) {
            double faceX = lowSide ? maxX : minX;
            return isPreviewXFacePartiallyInsidePortalAperture(portal, playerPosition, faceX, minY, maxY, minZ, maxZ,
                    sideLateralMargin, verticalMargin);
        }
        double faceZ = lowSide ? maxZ : minZ;
        return isPreviewZFacePartiallyInsidePortalAperture(portal, playerPosition, minX, maxX, minY, maxY, faceZ,
                sideLateralMargin, verticalMargin);
    }

    private boolean isPreviewXFacePartiallyInsidePortalAperture(PortalSurface portal,
                                                                Pos playerPosition,
                                                                double x,
                                                                double minY,
                                                                double maxY,
                                                                double minZ,
                                                                double maxZ,
                                                                double lateralMargin,
                                                                double verticalMargin) {
        return isPreviewFaceGridInsidePortalAperture(portal, playerPosition,
                x, x, minY, maxY, minZ, maxZ, lateralMargin, verticalMargin);
    }

    private boolean isPreviewZFacePartiallyInsidePortalAperture(PortalSurface portal,
                                                                Pos playerPosition,
                                                                double minX,
                                                                double maxX,
                                                                double minY,
                                                                double maxY,
                                                                double z,
                                                                double lateralMargin,
                                                                double verticalMargin) {
        return isPreviewFaceGridInsidePortalAperture(portal, playerPosition,
                minX, maxX, minY, maxY, z, z, lateralMargin, verticalMargin);
    }


    private boolean isPreviewFaceGridInsidePortalAperture(PortalSurface portal,
                                                          Pos playerPosition,
                                                          double minX,
                                                          double maxX,
                                                          double minY,
                                                          double maxY,
                                                          double minZ,
                                                          double maxZ,
                                                          double lateralMargin,
                                                          double verticalMargin) {
        int samples = Math.max(2, Math.min(9, config.portalPreviewEdgeFaceSampleGrid));
        for (int ix = 0; ix < samples; ix++) {
            double x = lerp(minX, maxX, sampleFraction(ix, samples));
            for (int iy = 0; iy < samples; iy++) {
                double y = lerp(minY, maxY, sampleFraction(iy, samples));
                for (int iz = 0; iz < samples; iz++) {
                    double z = lerp(minZ, maxZ, sampleFraction(iz, samples));
                    PortalProjection projection = projectPointToPortalAperture(portal, playerPosition, x, y, z);
                    if (projection != null && isProjectionInsideAperture(portal, projection, lateralMargin, verticalMargin)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private double sampleFraction(int index, int samples) {
        if (samples <= 1) {
            return 0.5D;
        }
        return (index + 0.5D) / samples;
    }

    private double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private double previewSideFaceApertureMargin(double baseLateralMargin) {
        return Math.max(0.0D, Math.min(2.0D, Math.max(baseLateralMargin, config.portalPreviewSideFaceApertureMarginBlocks)));
    }

    private double previewApertureFloorCeilingMargin(double baseVerticalMargin) {
        // The ordinary vertical margin is tuned to prevent side/top leakage around
        // the frame. Add a bounded extra allowance only for floor/ceiling face tests
        // so the destination floor can be visible through the opening without
        // turning the whole source-side approach into target-world blocks.
        double configured = Math.max(0.0D, config.portalPreviewApertureVerticalMarginBlocks);
        return Math.max(baseVerticalMargin, Math.min(2.5D, configured + 0.65D));
    }

    private PortalProjection projectPointToPortalAperture(PortalSurface portal,
                                                          Pos playerPosition,
                                                          double pointX,
                                                          double pointY,
                                                          double pointZ) {
        double eyeX = playerPosition.x();
        double eyeY = playerPosition.y() + 1.62D;
        double eyeZ = playerPosition.z();
        double dx = pointX - eyeX;
        double dy = pointY - eyeY;
        double dz = pointZ - eyeZ;

        double t;
        double hitLateral;
        double hitY;
        if (portal.axis() == Axis.X) {
            if (Math.abs(dz) < 1.0E-6D) {
                return null;
            }
            double planeZ = portal.centerZ() + 0.5D;
            t = (planeZ - eyeZ) / dz;
            if (t <= 0.0D || t >= 1.0D) {
                return null;
            }
            hitLateral = eyeX + dx * t;
            hitY = eyeY + dy * t;
        } else {
            if (Math.abs(dx) < 1.0E-6D) {
                return null;
            }
            double planeX = portal.centerX() + 0.5D;
            t = (planeX - eyeX) / dx;
            if (t <= 0.0D || t >= 1.0D) {
                return null;
            }
            hitLateral = eyeZ + dz * t;
            hitY = eyeY + dy * t;
        }
        return new PortalProjection(hitLateral, hitY);
    }

    private boolean isProjectionInsideAperture(PortalSurface portal, PortalProjection projection, double lateralMargin, double verticalMargin) {
        double safeLateralMargin = Math.max(0.0D, lateralMargin);
        double safeVerticalMargin = Math.max(0.0D, verticalMargin);
        double minLateral = portal.minLateral() - safeLateralMargin;
        double maxLateral = portal.maxLateral() + 1.0D + safeLateralMargin;
        if (projection.lateral() < minLateral || projection.lateral() > maxLateral) {
            return false;
        }
        double minY = portal.minY() - safeVerticalMargin;
        double maxY = portal.maxY() + 1.0D + safeVerticalMargin;
        return projection.y() >= minY && projection.y() <= maxY;
    }

    private double previewApertureVerticalMargin() {
        return Math.max(0.0D, Math.min(2.0D, Math.max(config.portalPreviewRayMarginBlocks, config.portalPreviewApertureVerticalMarginBlocks)));
    }


    private boolean isPortalPreviewActiveForPlayer(PortalSurface portal, Pos playerPosition, ActivePreview existing) {
        if (isLookingThroughPortal(portal, playerPosition)) {
            return true;
        }
        if (!config.portalPreviewKeepAliveWhileNearPortal) {
            return false;
        }

        // Once a player has an active preview for this portal, keep it alive while
        // their eye remains in the near-portal volume and their horizontal view is
        // still generally portal-facing. This keeps looking down at the entry floor
        // stable without keeping source-side ghost blocks alive after the player
        // turns fully away from the portal.
        if (existing != null && portal.key().equals(existing.portalKey()) && isInPortalPreviewKeepAliveZone(portal, playerPosition)) {
            return true;
        }
        return isInPortalPreviewKeepAliveZone(portal, playerPosition);
    }

    private boolean isInPortalPreviewKeepAliveZone(PortalSurface portal, Pos playerPosition) {
        if (!isInPortalPreviewKeepAliveGeometry(portal, playerPosition)) {
            return false;
        }

        Direction normal = previewNormalBehindPortal(portal, playerPosition);
        double yawRadians = Math.toRadians(playerPosition.yaw());
        double yawX = -Math.sin(yawRadians);
        double yawZ = Math.cos(yawRadians);
        double dot = yawX * normal.dx() + yawZ * normal.dz();
        return dot >= Math.max(-0.95D, Math.min(0.95D, config.portalPreviewKeepAliveMinHorizontalDot));
    }

    private boolean isInPortalPreviewKeepAliveGeometry(PortalSurface portal, Pos playerPosition) {
        double distance = Math.abs(signedDistanceToPortalPlane(portal, playerPosition));
        double maxDistance = Math.max(0.75D, config.portalPreviewKeepAliveDistanceBlocks);
        if (distance > maxDistance) {
            return false;
        }

        double lateral = portal.axis() == Axis.X ? playerPosition.x() : playerPosition.z();
        double lateralMargin = Math.max(0.5D, config.portalPreviewKeepAliveLateralMarginBlocks);
        if (lateral < portal.minLateral() - lateralMargin || lateral > portal.maxLateral() + 1.0D + lateralMargin) {
            return false;
        }

        double eyeY = playerPosition.y() + 1.62D;
        double verticalMargin = Math.max(0.5D, config.portalPreviewKeepAliveVerticalMarginBlocks);
        return eyeY >= portal.minY() - verticalMargin && eyeY <= portal.maxY() + 1.0D + verticalMargin;
    }

    private String apertureClipViewKey(Pos position, boolean apertureClipActive) {
        if ((!config.portalPreviewClipBlocksToEyeAperture && !apertureClipActive) || position == null) {
            return "locked";
        }

        // The aperture clip depends on eye position, not crosshair direction.
        // Quantizing only position lets stale clipped/side-view blocks be restored
        // when the player steps around the frame, while still allowing the preview
        // to stay stable when the player looks down/up inside the portal.
        int x = (int) Math.floor(position.x() * 4.0D);
        int y = (int) Math.floor((position.y() + 1.62D) * 4.0D);
        int z = (int) Math.floor(position.z() * 4.0D);
        return x + ":" + y + ":" + z;
    }

    private String entryGhostViewKey(PortalSurface portal, Pos position, Direction sourceNormal, int entryGhostDepth) {
        if (entryGhostDepth <= 0 || portal == null || position == null || sourceNormal == null) {
            return "off";
        }

        // Entry ghost clipping is intentionally tied to the player's current
        // source-side distance to the portal plane. Without this bucket, moving
        // forward can change which source-side blocks are between the player and
        // the portal while the preview key stays unchanged, leaving stale fake
        // blocks behind the player until the next unrelated key change.
        int normalSign = portal.axis() == Axis.X ? sourceNormal.dz() : sourceNormal.dx();
        double plane = portal.axis() == Axis.X ? portal.centerZ() + 0.5D : portal.centerX() + 0.5D;
        double playerAxis = portal.axis() == Axis.X ? position.z() : position.x();
        double distanceAlongNormal = (playerAxis - plane) * normalSign;
        int distanceBucket = (int) Math.floor(distanceAlongNormal * 4.0D);
        int yawBucket = Math.floorMod((int) Math.floor(playerYawDegrees(position) / 15.0D), 24);
        int pitchBucket = Math.max(-6, Math.min(6, (int) Math.floor(position.pitch() / 15.0D)));
        return normalSign + ":" + distanceBucket + ":" + yawBucket + ":" + pitchBucket;
    }

    private double playerYawDegrees(Pos position) {
        double yaw = position == null ? 0.0D : position.yaw();
        yaw %= 360.0D;
        if (yaw < 0.0D) {
            yaw += 360.0D;
        }
        return yaw;
    }

    private boolean isLookingThroughPortal(PortalSurface portal, Pos playerPosition) {
        Direction normal = previewNormalBehindPortal(portal, playerPosition);
        LookVector look = lookVector(playerPosition);

        // The preview must only exist when the player's actual view ray passes
        // through the vanilla portal opening. A broad near-portal/lateral check
        // makes fake target blocks visible from the side of the obsidian frame,
        // which looks like blocks are pasted onto/around the portal instead of
        // being seen through it.
        double dot = look.x() * normal.dx() + look.z() * normal.dz();
        if (dot < 0.18D) {
            return false;
        }

        if (!config.portalPreviewRequireLookRayHitPortalOpening) {
            return legacyBroadViewCheck(portal, playerPosition);
        }

        PortalRayHit hit = intersectLookRayWithPortalPlane(portal, playerPosition, look);
        if (hit == null) {
            return false;
        }

        double margin = Math.max(0.0D, config.portalPreviewRayMarginBlocks);
        double minLateral = portal.minLateral() - margin;
        double maxLateral = portal.maxLateral() + 1.0D + margin;
        if (hit.lateral() < minLateral || hit.lateral() > maxLateral) {
            return false;
        }

        double minY = portal.minY() - margin;
        double maxY = portal.maxY() + 1.0D + margin;
        return hit.y() >= minY && hit.y() <= maxY;
    }

    private boolean legacyBroadViewCheck(PortalSurface portal, Pos playerPosition) {
        int lateralMargin = Math.max(0, config.portalPreviewLateralRadiusBlocks) + 1;
        double lateral = portal.axis() == Axis.X ? playerPosition.x() : playerPosition.z();
        double minLateral = portal.minLateral() - lateralMargin;
        double maxLateral = portal.maxLateral() + 1.0D + lateralMargin;
        if (lateral < minLateral || lateral > maxLateral) {
            return false;
        }

        int configuredHeight = Math.max(1, config.portalPreviewHeightBlocks);
        int portalHeight = portal.height();
        int height = Math.max(portalHeight, configuredHeight);
        int sourceCenterY = Math.floorDiv(portal.minY() + portal.maxY(), 2);
        int baseY = sourceCenterY - Math.floorDiv(height, 2);
        double eyeY = playerPosition.y() + 1.62D;
        return eyeY >= baseY - 1.0D && eyeY <= baseY + height + 1.0D;
    }

    private PortalRayHit intersectLookRayWithPortalPlane(PortalSurface portal, Pos playerPosition, LookVector look) {
        double eyeX = playerPosition.x();
        double eyeY = playerPosition.y() + 1.62D;
        double eyeZ = playerPosition.z();

        double t;
        double hitX;
        double hitY;
        double hitZ;
        if (portal.axis() == Axis.X) {
            if (Math.abs(look.z()) < 1.0E-5D) {
                return null;
            }
            double planeZ = portal.centerZ() + 0.5D;
            t = (planeZ - eyeZ) / look.z();
            if (t <= 0.05D) {
                return null;
            }
            hitX = eyeX + look.x() * t;
            hitY = eyeY + look.y() * t;
            hitZ = planeZ;
            return new PortalRayHit(hitX, hitY, hitZ, hitX);
        }

        if (Math.abs(look.x()) < 1.0E-5D) {
            return null;
        }
        double planeX = portal.centerX() + 0.5D;
        t = (planeX - eyeX) / look.x();
        if (t <= 0.05D) {
            return null;
        }
        hitX = planeX;
        hitY = eyeY + look.y() * t;
        hitZ = eyeZ + look.z() * t;
        return new PortalRayHit(hitX, hitY, hitZ, hitZ);
    }

    private LookVector lookVector(Pos playerPosition) {
        double yawRadians = Math.toRadians(playerPosition.yaw());
        double pitchRadians = Math.toRadians(playerPosition.pitch());
        double horizontal = Math.cos(pitchRadians);
        double x = -Math.sin(yawRadians) * horizontal;
        double y = -Math.sin(pitchRadians);
        double z = Math.cos(yawRadians) * horizontal;
        return new LookVector(x, y, z);
    }

    private BlockPos targetBlockForPortalCoordinate(PortalSurface portal,
                                                     TargetPortalSurface targetPortal,
                                                     Pos targetCenter,
                                                     int targetCenterLateral,
                                                     int portalLateral,
                                                     int y,
                                                     Direction lateral,
                                                     Direction normal,
                                                     int depth) {
        double sourceCenterLateral = (portal.minLateral() + portal.maxLateral()) / 2.0D;
        double sourceCenterY = (portal.minY() + portal.maxY()) / 2.0D;
        double lateralOffset = portalLateral - sourceCenterLateral;
        double verticalOffset = y - sourceCenterY;

        if (targetPortal != null) {
            double targetPortalCenterLateral = (targetPortal.minLateral() + targetPortal.maxLateral()) / 2.0D;
            double targetPortalCenterY = (targetPortal.minY() + targetPortal.maxY()) / 2.0D;
            int targetLateral = (int) Math.round(targetPortalCenterLateral + lateralOffset);
            int targetY = (int) Math.round(targetPortalCenterY + verticalOffset);
            if (targetPortal.axis() == Axis.X) {
                return new BlockPos(
                        targetLateral,
                        targetY,
                        targetPortal.centerZ() + targetPortal.normal().dz() * depth
                );
            }
            return new BlockPos(
                    targetPortal.centerX() + targetPortal.normal().dx() * depth,
                    targetY,
                    targetLateral
            );
        }

        int sourceCenterLateralInt = portal.axis() == Axis.X ? portal.centerX() : portal.centerZ();
        int lateralOffsetInt = portalLateral - sourceCenterLateralInt;
        int dy = y - portal.minY();
        int targetBaseY = targetCenter.blockY() - Math.floorDiv(portal.height(), 2);
        return targetBlock(targetCenter, targetBaseY, targetCenterLateral, lateralOffsetInt, dy, lateral, normal, depth);
    }

    private BlockPos targetBlock(Pos targetCenter,
                                 int targetBaseY,
                                 int targetCenterLateral,
                                 int lateralOffset,
                                 int dy,
                                 Direction lateral,
                                 Direction normal,
                                 int depth) {
        int x = lateral.dx() != 0 ? targetCenterLateral + lateralOffset : targetCenter.blockX();
        int z = lateral.dz() != 0 ? targetCenterLateral + lateralOffset : targetCenter.blockZ();
        return new BlockPos(x + normal.dx() * depth, targetBaseY + dy, z + normal.dz() * depth);
    }

    /** Direction going through the portal, away from the player. */
    private Direction previewNormalBehindPortal(PortalSurface portal, Pos playerPosition) {
        if (portal.axis() == Axis.X) {
            return playerPosition.z() >= portal.centerZ() + 0.5D ? Direction.NEGATIVE_Z : Direction.POSITIVE_Z;
        }
        return playerPosition.x() >= portal.centerX() + 0.5D ? Direction.NEGATIVE_X : Direction.POSITIVE_X;
    }

    private Direction previewNormalForPlayer(PortalSurface portal, Pos playerPosition, ActivePreview existing) {
        Direction sensed = previewNormalBehindPortal(portal, playerPosition);
        if (existing == null || existing.sourceNormal() == null || !portal.key().equals(existing.portalKey())) {
            return sensed;
        }
        if (!isInPortalPreviewKeepAliveGeometry(portal, playerPosition)) {
            return sensed;
        }

        // While the player is inside/against the portal plane, tiny position changes
        // can flip the mathematically selected side. Keep the side that opened this
        // preview only while the player is still on that source/approach side or
        // almost exactly in the plane. Once they have moved through the plane on the
        // old normal side, continuing to lock the old normal makes the target-side
        // preview volume render around/behind the player.
        double distanceAlongExistingNormal = distanceAlongNormal(portal, playerPosition, existing.sourceNormal());
        if (distanceAlongExistingNormal > 0.20D) {
            return sensed;
        }

        double absDistance = Math.abs(signedDistanceToPortalPlane(portal, playerPosition));
        double lockDistance = Math.max(0.35D, Math.min(0.75D, Math.min(config.portalPreviewFullDepthDistanceBlocks, config.portalPreviewKeepAliveDistanceBlocks)));
        if (absDistance <= lockDistance) {
            return existing.sourceNormal();
        }
        return sensed;
    }


    private double distanceAlongNormal(PortalSurface portal, Pos playerPosition, Direction normal) {
        if (portal == null || playerPosition == null || normal == null) {
            return 0.0D;
        }
        int normalSign = portal.axis() == Axis.X ? normal.dz() : normal.dx();
        if (normalSign == 0) {
            return 0.0D;
        }
        return signedDistanceToPortalPlane(portal, playerPosition) * normalSign;
    }


    private String mapBlockFaceThroughPortal(String sourceFace, ActivePreviewInteractions interactions) {
        if (sourceFace == null || sourceFace.isBlank() || interactions == null) {
            return sourceFace;
        }
        String face = sourceFace.toUpperCase(Locale.ROOT);
        if (face.equals("UP") || face.equals("DOWN")) {
            return face;
        }
        Direction sourceDirection = directionForBlockFace(face);
        if (sourceDirection == null) {
            return face;
        }
        Direction sourceNormal = interactions.sourceNormal();
        Direction targetNormal = interactions.targetNormal();
        Direction sourceLateral = lateralDirection(interactions.sourceAxis());
        Direction targetLateral = lateralDirection(interactions.targetAxis());
        if (sourceNormal == null || targetNormal == null || sourceLateral == null || targetLateral == null) {
            return face;
        }
        if (sourceDirection == sourceNormal) {
            return blockFaceForDirection(targetNormal);
        }
        if (sourceDirection == opposite(sourceNormal)) {
            return blockFaceForDirection(opposite(targetNormal));
        }
        if (sourceDirection == sourceLateral) {
            return blockFaceForDirection(targetLateral);
        }
        if (sourceDirection == opposite(sourceLateral)) {
            return blockFaceForDirection(opposite(targetLateral));
        }
        return face;
    }

    private float mapYawThroughPortal(float sourceYaw, ActivePreviewInteractions interactions) {
        if (interactions == null || interactions.sourceNormal() == null || interactions.targetNormal() == null) {
            return sourceYaw;
        }
        Direction sourceLateral = lateralDirection(interactions.sourceAxis());
        Direction targetLateral = lateralDirection(interactions.targetAxis());
        if (sourceLateral == null || targetLateral == null) {
            return sourceYaw;
        }
        double yawRadians = Math.toRadians(sourceYaw);
        double sourceX = -Math.sin(yawRadians);
        double sourceZ = Math.cos(yawRadians);
        double through = sourceX * interactions.sourceNormal().dx() + sourceZ * interactions.sourceNormal().dz();
        double side = sourceX * sourceLateral.dx() + sourceZ * sourceLateral.dz();
        double targetX = through * interactions.targetNormal().dx() + side * targetLateral.dx();
        double targetZ = through * interactions.targetNormal().dz() + side * targetLateral.dz();
        if (Math.abs(targetX) < 1.0E-6D && Math.abs(targetZ) < 1.0E-6D) {
            return sourceYaw;
        }
        return (float) normalizeYawDegrees(Math.toDegrees(Math.atan2(-targetX, targetZ)));
    }

    private double normalizeYawDegrees(double yaw) {
        double result = yaw % 360.0D;
        if (result < -180.0D) {
            result += 360.0D;
        } else if (result > 180.0D) {
            result -= 360.0D;
        }
        return result;
    }

    private Direction directionForBlockFace(String face) {
        if (face == null) {
            return null;
        }
        return switch (face.toUpperCase(Locale.ROOT)) {
            case "EAST" -> Direction.POSITIVE_X;
            case "WEST" -> Direction.NEGATIVE_X;
            case "SOUTH" -> Direction.POSITIVE_Z;
            case "NORTH" -> Direction.NEGATIVE_Z;
            default -> null;
        };
    }

    private String blockFaceForDirection(Direction direction) {
        if (direction == null) {
            return null;
        }
        if (direction.dx() > 0) return "EAST";
        if (direction.dx() < 0) return "WEST";
        if (direction.dz() > 0) return "SOUTH";
        if (direction.dz() < 0) return "NORTH";
        return null;
    }

    private Direction lateralDirection(Axis axis) {
        if (axis == Axis.X) {
            return Direction.POSITIVE_X;
        }
        if (axis == Axis.Z) {
            return Direction.POSITIVE_Z;
        }
        return null;
    }

    private Direction opposite(Direction direction) {
        if (direction == null) {
            return null;
        }
        return switch (direction) {
            case POSITIVE_X -> Direction.NEGATIVE_X;
            case NEGATIVE_X -> Direction.POSITIVE_X;
            case POSITIVE_Z -> Direction.NEGATIVE_Z;
            case NEGATIVE_Z -> Direction.POSITIVE_Z;
        };
    }

    private Direction targetPreviewDepthDirection(TargetPortalSurface targetPortal, Direction fallback) {
        if (targetPortal != null && targetPortal.normal() != null) {
            return targetPortal.normal();
        }
        return fallback;
    }

    private void refreshPortalPreviewParticleContext(Player player,
                                                     PortalSurface portal,
                                                     Pos playerPosition,
                                                     PreviewVolume volume,
                                                     Map<ChunkPos, ChunkSnapshot> snapshots,
                                                     long now) {
        if (!config.portalPreviewParticlesEnabled || player == null || portal == null || playerPosition == null || volume == null || snapshots == null) {
            if (player != null) {
                activePreviewParticles.remove(player.getUuid());
            }
            return;
        }
        if (volume.localPositions().isEmpty() || volume.targetPositions().isEmpty()) {
            activePreviewParticles.remove(player.getUuid());
            return;
        }

        int maxDepth = Math.max(1, Math.min(Math.max(1, volume.depth()), Math.max(1, config.portalPreviewParticleDepthBlocks)));
        List<PreviewParticleCandidate> candidates = new ArrayList<>();
        for (int i = 0; i < volume.localPositions().size() && i < volume.targetPositions().size() && i < volume.depths().size(); i++) {
            int depth = volume.depths().get(i);
            if (depth <= 0 || depth > maxDepth) {
                continue;
            }
            BlockPos local = volume.localPositions().get(i);
            if (volume.airOnlyPositions().contains(local) || volume.maskOnlyPositions().contains(local)) {
                continue;
            }
            double x = local.x() + 0.5D;
            double y = local.y() + 0.5D;
            double z = local.z() + 0.5D;
            if (!isPreviewParticlePointVisibleThroughAperture(portal, playerPosition, x, y, z)) {
                continue;
            }
            BlockPos target = volume.targetPositions().get(i);
            Particle particle = ambientParticleForBiome(sampleBiomeAt(snapshots, target));
            if (particle == null) {
                continue;
            }
            candidates.add(new PreviewParticleCandidate(local, particle));
        }

        UUID playerId = player.getUuid();
        if (candidates.isEmpty()) {
            activePreviewParticles.remove(playerId);
            return;
        }

        ActivePreviewParticles previous = activePreviewParticles.get(playerId);
        long lastEmittedAtMillis = previous == null ? 0L : previous.lastEmittedAtMillis();
        activePreviewParticles.put(playerId, new ActivePreviewParticles(
                player,
                MeshDimension.normalize(playerDimensions.dimension(player)),
                portal,
                playerPosition,
                List.copyOf(candidates),
                now,
                lastEmittedAtMillis));
    }

    private void emitPortalPreviewParticlesTick(long now) {
        if (!config.portalPreviewParticlesEnabled || activePreviewParticles.isEmpty()) {
            return;
        }
        for (UUID playerId : new ArrayList<>(activePreviewParticles.keySet())) {
            emitPortalPreviewParticles(playerId, now);
        }
    }

    private void emitPortalPreviewParticles(UUID playerId, long now) {
        ActivePreviewParticles context = activePreviewParticles.get(playerId);
        if (context == null) {
            return;
        }
        Player player = context.player();
        ActivePreview preview = activePreviews.get(playerId);
        if (!config.portalPreviewParticlesEnabled || player == null || !player.isOnline() || preview == null) {
            activePreviewParticles.remove(playerId);
            return;
        }
        String currentDimension = MeshDimension.normalize(playerDimensions.dimension(player));
        if (!currentDimension.equals(context.sourceDimension()) || !currentDimension.equals(preview.sourceDimension())) {
            activePreviewParticles.remove(playerId);
            return;
        }

        long interval = Math.max(50L, config.portalPreviewParticleIntervalMillis);
        if (now - context.lastEmittedAtMillis() < interval) {
            return;
        }

        List<PreviewParticleCandidate> candidates = context.candidates();
        int maxSamples = Math.max(0, Math.min(16, config.portalPreviewParticleSamplesPerBurst));
        if (maxSamples <= 0 || candidates == null || candidates.isEmpty()) {
            activePreviewParticles.remove(playerId);
            return;
        }

        ThreadLocalRandom random = ThreadLocalRandom.current();
        int burstCount = Math.min(maxSamples, candidates.size());
        float offset = (float) Math.max(0.0D, Math.min(0.35D, config.portalPreviewParticleOffsetBlocks));
        for (int emitted = 0; emitted < burstCount; emitted++) {
            PreviewParticleCandidate candidate = candidates.get(random.nextInt(candidates.size()));
            double x = candidate.pos().x() + 0.15D + random.nextDouble(0.70D);
            double y = candidate.pos().y() + 0.15D + random.nextDouble(0.70D);
            double z = candidate.pos().z() + 0.15D + random.nextDouble(0.70D);
            if (!isPreviewParticlePointVisibleThroughAperture(context.portal(), context.playerPosition(), x, y, z)) {
                continue;
            }
            player.sendPacket(new ParticlePacket(candidate.particle(), false, false, x, y, z, offset, offset, offset, 0.0F, 1));
        }
        activePreviewParticles.put(playerId, new ActivePreviewParticles(
                player,
                context.sourceDimension(),
                context.portal(),
                context.playerPosition(),
                candidates,
                context.lastContextUpdatedAtMillis(),
                now));
    }

    private boolean isPreviewParticlePointVisibleThroughAperture(PortalSurface portal, Pos playerPosition, double x, double y, double z) {
        PortalProjection projection = projectPointToPortalAperture(portal, playerPosition, x, y, z);
        if (projection == null) {
            return false;
        }
        double margin = Math.max(0.0D, Math.min(0.08D, config.portalPreviewRayMarginBlocks));
        return isProjectionInsideAperture(portal, projection, margin, margin);
    }

    private String sampleBiomeAt(Map<ChunkPos, ChunkSnapshot> snapshots, BlockPos target) {
        if (snapshots == null || target == null) {
            return null;
        }
        ChunkSnapshot snapshot = snapshots.get(new ChunkPos(Math.floorDiv(target.x(), 16), Math.floorDiv(target.z(), 16)));
        if (snapshot == null || snapshot.biomes().isEmpty()) {
            return null;
        }

        ChunkBiome best = null;
        long bestDistance = Long.MAX_VALUE;
        for (ChunkBiome biome : snapshot.biomes()) {
            long dx = biome.blockX() - (long) target.x();
            long dy = biome.y() - (long) target.y();
            long dz = biome.blockZ() - (long) target.z();
            long distance = dx * dx + dy * dy + dz * dz;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = biome;
            }
        }
        return best == null ? null : best.biome();
    }

    private Particle ambientParticleForBiome(String biome) {
        if (biome == null || biome.isBlank()) {
            return null;
        }
        return switch (MeshDimension.normalize(biome)) {
            case "minecraft:basalt_deltas" -> Particle.WHITE_ASH;
            case "minecraft:crimson_forest" -> Particle.CRIMSON_SPORE;
            case "minecraft:warped_forest" -> Particle.WARPED_SPORE;
            case "minecraft:soul_sand_valley" -> Particle.ASH;
            default -> null;
        };
    }

    private List<BlockPos> targetPositionsForFetch(List<BlockPos> basePositions, Direction targetStep) {
        if (basePositions == null || basePositions.isEmpty()) {
            return List.of();
        }
        // Fetch exactly the target coordinates that will be rendered. Earlier
        // portal-owned air handling expanded this list and then copied the first
        // deeper solid target block forward into a near mask coordinate. That hid
        // source leaks, but it also collapsed depth and made walls/floors jump
        // closer to the portal. Deeper target blocks are already part of the normal
        // preview volume and must render at their real depth instead.
        return basePositions;
    }

    private Map<ChunkPos, ChunkSnapshot> fetchSnapshots(ShardRoute owner, List<BlockPos> targetPositions) throws Exception {
        Map<ChunkPos, ChunkSnapshot> snapshots = new HashMap<>();
        for (BlockPos pos : targetPositions) {
            ChunkPos chunk = new ChunkPos(Math.floorDiv(pos.x(), 16), Math.floorDiv(pos.z(), 16));
            if (snapshots.containsKey(chunk)) {
                continue;
            }
            Optional<ShardRoute> strictOwner = directory.ownerForChunkIfInBounds(owner.dimension(), chunk.x(), chunk.z());
            if (strictOwner.isEmpty() || !strictOwner.get().shardId().equals(owner.shardId())) {
                continue;
            }
            snapshots.put(chunk, cachedPreviewChunkSnapshot(owner, chunk));
        }
        return snapshots;
    }

    private ChunkSnapshot cachedPreviewChunkSnapshot(ShardRoute owner, ChunkPos chunk) throws Exception {
        long ttl = Math.max(0L, config.portalPreviewSnapshotCacheMillis);
        if (ttl <= 0L) {
            return shardClient.chunkSnapshot(owner, chunk.x(), chunk.z());
        }

        long now = System.currentTimeMillis();
        PreviewChunkCacheKey key = new PreviewChunkCacheKey(owner.shardId(), owner.dimension(), chunk.x(), chunk.z());
        CachedPreviewChunk cached = previewSnapshotCache.get(key);
        if (cached != null && now - cached.cachedAtMillis() <= ttl) {
            return cached.snapshot();
        }

        ChunkSnapshot snapshot = shardClient.chunkSnapshot(owner, chunk.x(), chunk.z());
        previewSnapshotCache.put(key, new CachedPreviewChunk(snapshot, now));
        return snapshot;
    }

    private Block applyInlinePreviewLightCompensation(Block sourceBlock, Block fakeBlock) {
        if (!config.portalPreviewLightCompensationEnabled || !config.portalPreviewLightCompensationReplaceAir) {
            return fakeBlock;
        }
        if (!isPreviewLightEmitter(sourceBlock) || isPreviewLightEmitter(fakeBlock) || !isPreviewAir(fakeBlock)) {
            return fakeBlock;
        }
        Block carrier = portalPreviewLightCompensationBlock();
        return isPreviewAir(carrier) ? fakeBlock : carrier;
    }

    private void addSupplementalPreviewLightCarrier(String sourceDimension,
                                                    BlockPos sourcePos,
                                                    Block sourceBlock,
                                                    Block fakeBlock,
                                                    List<PreviewBlock> blocks,
                                                    Map<BlockPos, Block> originalBlocks,
                                                    Set<BlockPos> occupiedPositions) {
        if (!config.portalPreviewLightCompensationEnabled || !config.portalPreviewLightCompensationNearbyCarriers) {
            return;
        }
        boolean sourceLightHidden = isPreviewLightEmitter(sourceBlock) && !isPreviewLightEmitter(fakeBlock);
        boolean targetLightNeedsCarrier = config.portalPreviewLightCompensationForTargetLights && isPreviewLightEmitter(fakeBlock);
        if (!sourceLightHidden && !targetLightNeedsCarrier) {
            return;
        }

        Block carrier = portalPreviewLightCompensationBlock();
        if (isPreviewAir(carrier)) {
            return;
        }
        BlockPos carrierPos = findPreviewLightCarrierPosition(sourceDimension, sourcePos, occupiedPositions);
        if (carrierPos == null) {
            return;
        }

        originalBlocks.putIfAbsent(carrierPos, realBlock(sourceDimension, carrierPos.x(), carrierPos.y(), carrierPos.z()));
        occupiedPositions.add(carrierPos);
        blocks.add(new PreviewBlock(carrierPos, carrier));
    }

    private BlockPos findPreviewLightCarrierPosition(String sourceDimension, BlockPos origin, Set<BlockPos> occupiedPositions) {
        if (origin == null) {
            return null;
        }
        int radius = Math.max(0, Math.min(4, config.portalPreviewLightCompensationSearchRadiusBlocks));
        if (radius <= 0) {
            return null;
        }

        int[][] preferred = new int[][] {
                {0, 1, 0}, {0, 0, 1}, {0, 0, -1}, {1, 0, 0}, {-1, 0, 0},
                {0, -1, 0}, {1, 1, 0}, {-1, 1, 0}, {0, 1, 1}, {0, 1, -1}
        };
        for (int[] offset : preferred) {
            BlockPos candidate = new BlockPos(origin.x() + offset[0], origin.y() + offset[1], origin.z() + offset[2]);
            if (isValidPreviewLightCarrierPosition(sourceDimension, candidate, occupiedPositions)) {
                return candidate;
            }
        }

        for (int distance = 1; distance <= radius; distance++) {
            for (int dx = -distance; dx <= distance; dx++) {
                for (int dy = -distance; dy <= distance; dy++) {
                    for (int dz = -distance; dz <= distance; dz++) {
                        if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) != distance) {
                            continue;
                        }
                        BlockPos candidate = new BlockPos(origin.x() + dx, origin.y() + dy, origin.z() + dz);
                        if (isValidPreviewLightCarrierPosition(sourceDimension, candidate, occupiedPositions)) {
                            return candidate;
                        }
                    }
                }
            }
        }
        return null;
    }

    private boolean isValidPreviewLightCarrierPosition(String sourceDimension, BlockPos candidate, Set<BlockPos> occupiedPositions) {
        if (candidate == null || occupiedPositions.contains(candidate)) {
            return false;
        }
        Block real = realBlock(sourceDimension, candidate.x(), candidate.y(), candidate.z());
        return isPreviewAir(real);
    }

    private Block portalPreviewLightCompensationBlock() {
        String key = config.portalPreviewLightCompensationBlock;
        if (key == null || key.isBlank()) {
            return Block.AIR;
        }
        Block carrier = ChunkSnapshotApplier.block(key);
        return carrier == null ? Block.AIR : carrier;
    }

    private Block previewBlockAt(Map<ChunkPos, ChunkSnapshot> snapshots,
                                 BlockPos position,
                                 int sampleDepth,
                                 int maxDepth,
                                 Direction targetStep,
                                 boolean allowAirRaycast) {
        // Keep this method signature for the existing call sites, but intentionally
        // ignore allowAirRaycast. Target-air fallback must not ray-march to a deeper
        // solid block and render that block at the current local coordinate. Doing
        // so collapses depth and makes distant target walls/floors appear right at
        // the portal edge. The correct behavior is: render the direct target sample
        // here, then let later preview depth layers render farther target blocks at
        // their actual mapped depth.
        Block fake = rawPreviewBlockAt(snapshots, position);
        Block fog = previewFogBlock(fake, sampleDepth, maxDepth);
        return fog == null ? fake : fog;
    }

    private Block portalPreviewTargetAirMaskBlock() {
        String key = config.portalPreviewTargetAirMaskBlock;
        if (key == null || key.isBlank()) {
            return Block.AIR;
        }
        Block mask = ChunkSnapshotApplier.block(key);
        return mask == null ? Block.AIR : mask;
    }

    private Block rawPreviewBlockAt(Map<ChunkPos, ChunkSnapshot> snapshots, BlockPos position) {
        ChunkSnapshot snapshot = snapshots.get(new ChunkPos(Math.floorDiv(position.x(), 16), Math.floorDiv(position.z(), 16)));
        if (snapshot == null) {
            return Block.AIR;
        }
        for (ChunkBlock block : snapshot.blocks()) {
            if (block.blockX() == position.x() && block.y() == position.y() && block.blockZ() == position.z()) {
                Block fake = ChunkSnapshotApplier.block(block.block());
                return isPreviewOpaquePortalSurface(fake) ? Block.AIR : fake;
            }
        }
        for (BlockLayer layer : snapshot.layers()) {
            if (position.y() >= layer.fromY() && position.y() < layer.toY()) {
                Block fake = ChunkSnapshotApplier.block(layer.block());
                return isPreviewOpaquePortalSurface(fake) ? Block.AIR : fake;
            }
        }
        return Block.AIR;
    }

    private Block previewFogBlock(Block fake, int sampleDepth, int maxDepth) {
        if (!config.portalPreviewFadeAtMaxDepthEnabled) {
            return null;
        }
        // ServerMesh cannot do a true shader/alpha fog on a vanilla client. The
        // closest server-side illusion is to fill target-side air at the far end
        // of the preview volume with increasingly dark translucent glass. Keep
        // real target solids visible; only air becomes fog, so this no longer
        // looks like a hard concrete wall replacing the destination scene.
        if (!isPreviewAir(fake)) {
            return null;
        }
        int fadeDepth = Math.max(0, config.portalPreviewFadeDepthBlocks);
        if (fadeDepth <= 0 || sampleDepth <= 0 || maxDepth <= 0) {
            return null;
        }
        int configuredFullDepth = Math.max(1, config.portalPreviewDepthBlocks);
        if (maxDepth < configuredFullDepth) {
            return null;
        }
        int firstFadeDepth = Math.max(1, maxDepth - fadeDepth + 1);
        if (sampleDepth < firstFadeDepth) {
            return null;
        }
        int fadeIndex = sampleDepth - firstFadeDepth;
        return previewFogLayerBlock(fadeIndex, fadeDepth);
    }

    private Block previewFogLayerBlock(int fadeIndex, int fadeDepth) {
        int depth = Math.max(1, fadeDepth);
        int index = Math.max(0, Math.min(depth - 1, fadeIndex));
        double progress = (double) (index + 1) / (double) depth;

        String key;
        if (progress < 0.34D) {
            key = "minecraft:gray_stained_glass";
        } else if (progress < 0.67D) {
            key = "minecraft:black_stained_glass";
        } else {
            key = config.portalPreviewFadeBlock;
        }

        Block fade = ChunkSnapshotApplier.block(key);
        if (!isPreviewAir(fade)) {
            return fade;
        }
        return ChunkSnapshotApplier.block("minecraft:tinted_glass");
    }

    private boolean isPreviewLightEmitter(Block block) {
        if (block == null || block.key() == null) {
            return false;
        }
        String key = block.key().asString();
        String state = block.state() == null ? "" : block.state().toLowerCase(Locale.ROOT);
        if ("minecraft:light".equals(key)) return true;
        if ("minecraft:glowstone".equals(key)) return true;
        if ("minecraft:sea_lantern".equals(key)) return true;
        if ("minecraft:shroomlight".equals(key)) return true;
        if (key.endsWith("_froglight")) return true;
        if ("minecraft:end_rod".equals(key)) return true;
        if ("minecraft:beacon".equals(key)) return true;
        if ("minecraft:conduit".equals(key)) return true;
        if ("minecraft:jack_o_lantern".equals(key)) return true;
        if ("minecraft:torch".equals(key) || "minecraft:soul_torch".equals(key) || "minecraft:redstone_torch".equals(key)) return true;
        if ("minecraft:lantern".equals(key) || "minecraft:soul_lantern".equals(key)) return true;
        if ("minecraft:campfire".equals(key) || "minecraft:soul_campfire".equals(key)) return !state.contains("lit=false");
        if ("minecraft:redstone_lamp".equals(key)) return state.contains("lit=true");
        if ("minecraft:furnace".equals(key) || "minecraft:blast_furnace".equals(key) || "minecraft:smoker".equals(key)) return state.contains("lit=true");
        if ("minecraft:lava".equals(key) || "minecraft:fire".equals(key) || "minecraft:soul_fire".equals(key)) return true;
        if ("minecraft:magma_block".equals(key) || "minecraft:crying_obsidian".equals(key)) return true;
        return false;
    }

    private boolean isPreviewAir(Block block) {
        if (block == null || block.key() == null) {
            return true;
        }
        String key = block.key().asString();
        return "minecraft:air".equals(key)
                || "minecraft:cave_air".equals(key)
                || "minecraft:void_air".equals(key);
    }

    private boolean isPreviewOpaquePortalSurface(Block block) {
        if (block == null || block.key() == null) {
            return false;
        }
        String key = block.key().asString();
        return "minecraft:nether_portal".equals(key);
    }


    private Pos portalCenterPosition(PortalSurface portal, Pos playerPosition) {
        double centerY = (portal.minY() + portal.maxY() + 1) / 2.0D;
        double centerX;
        double centerZ;
        if (portal.axis() == Axis.X) {
            centerX = (portal.minLateral() + portal.maxLateral() + 1) / 2.0D;
            centerZ = portal.centerZ() + 0.5D;
        } else {
            centerX = portal.centerX() + 0.5D;
            centerZ = (portal.minLateral() + portal.maxLateral() + 1) / 2.0D;
        }
        return new Pos(centerX, centerY, centerZ, playerPosition.yaw(), playerPosition.pitch());
    }

    private Pos targetPosition(String sourceDimension, String targetDimension, Pos sourcePosition) {
        double targetX = PortalCoordinateMapper.mapX(sourceDimension, targetDimension, sourcePosition.x());
        double targetZ = PortalCoordinateMapper.mapZ(sourceDimension, targetDimension, sourcePosition.z());
        double targetY = Math.max(config.portalTargetMinY, Math.min(config.portalTargetMaxY, sourcePosition.y()));
        return new Pos(targetX, targetY, targetZ, sourcePosition.yaw(), sourcePosition.pitch());
    }

    private String targetNetherDimension(String sourceDimension) {
        String source = MeshDimension.normalize(sourceDimension);
        if (MeshDimension.OVERWORLD.equals(source)) {
            return MeshDimension.NETHER;
        }
        if (MeshDimension.NETHER.equals(source)) {
            return MeshDimension.OVERWORLD;
        }
        return null;
    }

    private Block realBlock(String dimension, int x, int y, int z) {
        try {
            return instances.instance(dimension).getBlock(x, y, z, Condition.NONE);
        } catch (Throwable ignored) {
            return Block.AIR;
        }
    }

    private PortalFrameGeometry.Axis toSharedAxis(Axis axis) {
        return axis == Axis.Z ? PortalFrameGeometry.Axis.Z : PortalFrameGeometry.Axis.X;
    }

    private Axis fromSharedAxis(PortalFrameGeometry.Axis axis) {
        return axis == PortalFrameGeometry.Axis.Z ? Axis.Z : Axis.X;
    }

    private boolean isNetherPortal(Block block) {
        return block != null && block.key() != null && "minecraft:nether_portal".equals(block.key().asString());
    }

    private Axis portalAxis(Block block) {
        String state = block == null ? "" : block.state().toLowerCase(Locale.ROOT);
        if (state.contains("axis=z")) {
            return Axis.Z;
        }
        return Axis.X;
    }

    private enum Axis { X, Z }

    private enum Direction {
        POSITIVE_X(1, 0),
        NEGATIVE_X(-1, 0),
        POSITIVE_Z(0, 1),
        NEGATIVE_Z(0, -1);

        private final int dx;
        private final int dz;

        Direction(int dx, int dz) {
            this.dx = dx;
            this.dz = dz;
        }

        public int dx() {
            return dx;
        }

        public int dz() {
            return dz;
        }
    }

    private record PortalCandidate(int x, int y, int z, Axis axis) {}

    private record PortalSurface(Axis axis,
                                 List<BlockPos> positions,
                                 int minY,
                                 int maxY,
                                 int minLateral,
                                 int maxLateral,
                                 int centerX,
                                 int centerZ) {
        int height() {
            return Math.max(1, maxY - minY + 1);
        }

        String key() {
            return axis + ":" + minY + ":" + maxY + ":" + minLateral + ":" + maxLateral + ":" + centerX + ":" + centerZ;
        }
    }

    private record BlockPos(int x, int y, int z) {}

    private record ChunkPos(int x, int z) {}

    private record PreviewBlock(BlockPos pos, Block block) {}

    public record PortalPreviewPerformanceStats(int activePreviews,
                                                long refreshes,
                                                long blocksConsidered,
                                                long blocksChanged,
                                                long blocksUnchanged,
                                                long blocksRestored,
                                                long noopRefreshes,
                                                long sendBatches,
                                                long blockPackets,
                                                long surfaceMaskKeepalives,
                                                long surfaceMaskSuppressed) {}

    public record PortalEntityProjectionAnchor(double sourceX,
                                               double sourceY,
                                               double sourceZ,
                                               double targetX,
                                               double targetY,
                                               double targetZ,
                                               int depth) {}

    public record PortalEntityProjectionContext(String sourceDimension,
                                                String targetDimension,
                                                ShardRoute owner,
                                                String portalKey,
                                                int sourceNormalX,
                                                int sourceNormalZ,
                                                int targetNormalX,
                                                int targetNormalZ,
                                                int sourceLateralX,
                                                int sourceLateralZ,
                                                int targetLateralX,
                                                int targetLateralZ,
                                                double targetCenterX,
                                                double targetCenterY,
                                                double targetCenterZ,
                                                List<PortalEntityProjectionAnchor> anchors,
                                                long updatedAtMillis) {}

    private record PreviewParticleCandidate(BlockPos pos, Particle particle) {}

    private record PreviewInteractionBlock(BlockPos targetPos, String targetBlockKey, int depth) {}

    private record ActivePreviewInteractions(String sourceDimension,
                                             String targetDimension,
                                             String portalKey,
                                             Direction sourceNormal,
                                             Axis sourceAxis,
                                             Direction targetNormal,
                                             Axis targetAxis,
                                             ShardRoute owner,
                                             Map<BlockPos, PreviewInteractionBlock> blocks,
                                             long updatedAtMillis) {}

    public record PortalInteractionTarget(String sourceDimension,
                                          String targetDimension,
                                          ShardRoute owner,
                                          BlockVec sourceBlock,
                                          BlockVec targetBlock,
                                          String targetBlockKey,
                                          String mappedBlockFace,
                                          float mappedYaw,
                                          int depth) {}

    private record ActivePreviewParticles(Player player,
                                          String sourceDimension,
                                          PortalSurface portal,
                                          Pos playerPosition,
                                          List<PreviewParticleCandidate> candidates,
                                          long lastContextUpdatedAtMillis,
                                          long lastEmittedAtMillis) {}

    public record PreviewTransferTarget(ShardRoute owner, PortalResolveResponse response, long cachedAtMillis) {}

    private record PreviewTransferHint(String sourceDimension,
                                       String targetDimension,
                                       String portalType,
                                       String sourcePortalKey,
                                       int sourceNormalX,
                                       int sourceNormalZ,
                                       String sourcePortalAxis,
                                       ShardRoute owner,
                                       PortalResolveResponse response,
                                       long cachedAtMillis) {}

    private record PreviewVolume(List<BlockPos> localPositions,
                                 List<BlockPos> targetPositions,
                                 List<Integer> depths,
                                 Set<BlockPos> airOnlyPositions,
                                 Set<BlockPos> maskOnlyPositions,
                                 Set<BlockPos> targetFillMaskPositions,
                                 int depth,
                                 int lateralExpansion,
                                 int verticalExpansion,
                                 int entryGhostDepth,
                                 boolean apertureClipped) {}

    private record TargetPortalSurface(Axis axis,
                                       int minY,
                                       int maxY,
                                       int minLateral,
                                       int maxLateral,
                                       int centerX,
                                       int centerZ,
                                       Direction normal) {
        String key() {
            return axis + ":" + minY + ":" + maxY + ":" + minLateral + ":" + maxLateral + ":" + centerX + ":" + centerZ + ":" + normal;
        }
    }

    private record ResolvedPreviewTarget(ShardRoute owner, Pos position, boolean resolvedByPaper, TargetPortalSurface targetPortal, PortalResolveResponse response) {}

    private record LookVector(double x, double y, double z) {}

    private record PortalRayHit(double x, double y, double z, double lateral) {}

    private record PortalProjection(double lateral, double y) {}

    private record ActivePreview(String previewKey,
                                 String sourceDimension,
                                 String portalKey,
                                 Direction sourceNormal,
                                 Set<BlockPos> positions,
                                 Map<BlockPos, Block> originalBlocks,
                                 Map<BlockPos, Block> renderedBlocks,
                                 long lastRenderedAtMillis,
                                 long lastSurfaceMaskSentAtMillis) {}

    private record PreviewPrewarm(String key, long lastPrewarmedAtMillis) {}

    private record PreviewResolveCacheKey(String shardId,
                                          String sourceDimension,
                                          String targetDimension,
                                          int targetBlockX,
                                          int targetBlockY,
                                          int targetBlockZ,
                                          String sourcePortalKey,
                                          int sourceNormalX,
                                          int sourceNormalZ) {}

    private record CachedResolvedPreviewTarget(ResolvedPreviewTarget target, long cachedAtMillis) {}

    private record PreviewChunkCacheKey(String shardId, String dimension, int chunkX, int chunkZ) {}

    private record CachedPreviewChunk(ChunkSnapshot snapshot, long cachedAtMillis) {}
}

