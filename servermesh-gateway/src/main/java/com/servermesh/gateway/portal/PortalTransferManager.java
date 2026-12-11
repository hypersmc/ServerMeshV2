package com.servermesh.gateway.portal;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.common.world.PortalCoordinateMapper;
import com.servermesh.common.world.PortalResolveRequest;
import com.servermesh.common.world.PortalResolveResponse;
import com.servermesh.common.world.PrewarmChunksRequest;
import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.chunk.InterestWindowStreamer;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.player.PlayerPersistenceStore;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.gateway.world.GatewayDimensionInstances;
import com.servermesh.nodeapi.MeshNodeClient;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.GameMode;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.Block.Getter.Condition;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Conservative vanilla-portal transfer foundation.
 *
 * This does not implement the visual portal-preview pocket. It only detects standing
 * in real portal blocks, resolves the target mesh dimension, prewarms the target
 * chunks, switches the player's mesh dimension/instance and re-promotes authority
 * on the target dimension shard.
 */
public final class PortalTransferManager {
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final ShardHealthMonitor healthMonitor;
    private final MeshNodeClient shardClient;
    private final InterestWindowStreamer streamer;
    private final AuthorityRouter authorityRouter;
    private final PlayerDimensionManager playerDimensions;
    private final PlayerPersistenceStore persistenceStore;
    private final GatewayDimensionInstances instances;
    private final PortalPreviewManager previewManager;
    private final Map<UUID, PortalWarmup> warmups = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastTransferMillis = new ConcurrentHashMap<>();
    private final Map<UUID, PortalExitLatch> exitLatches = new ConcurrentHashMap<>();

    public PortalTransferManager(GatewayConfig config,
                                 RegionDirectory directory,
                                 ShardHealthMonitor healthMonitor,
                                 MeshNodeClient shardClient,
                                 InterestWindowStreamer streamer,
                                 AuthorityRouter authorityRouter,
                                 PlayerDimensionManager playerDimensions,
                                 PlayerPersistenceStore persistenceStore,
                                 GatewayDimensionInstances instances,
                                 PortalPreviewManager previewManager) {
        this.config = Objects.requireNonNull(config, "config");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
        this.shardClient = Objects.requireNonNull(shardClient, "shardClient");
        this.streamer = Objects.requireNonNull(streamer, "streamer");
        this.authorityRouter = Objects.requireNonNull(authorityRouter, "authorityRouter");
        this.playerDimensions = Objects.requireNonNull(playerDimensions, "playerDimensions");
        this.persistenceStore = Objects.requireNonNull(persistenceStore, "persistenceStore");
        this.instances = Objects.requireNonNull(instances, "instances");
        this.previewManager = Objects.requireNonNull(previewManager, "previewManager");
    }

    /**
     * @return true if a transfer was performed and the caller should skip normal move routing for this tick.
     */
    public boolean handleMove(Player player, Pos next) {
        if (!config.portalTransferEnabled || player == null || next == null || !player.isOnline()) {
            return false;
        }

        UUID playerId = player.getUuid();
        long now = System.currentTimeMillis();

        String sourceDimension = playerDimensions.dimension(player);
        PortalContact contact = detectPortal(sourceDimension, next);
        if (contact == null) {
            // This check must happen before the duplicate-transfer cooldown. Otherwise a
            // player who exits the destination portal during the cooldown keeps the exit
            // latch until the cooldown expires, making the first one or two deliberate
            // return attempts look like they were ignored.
            warmups.remove(playerId);
            PortalExitLatch removed = exitLatches.remove(playerId);
            if (removed != null && config.portalPreviewDebug) {
                System.out.printf(Locale.ROOT,
                        "[gateway] portal exit latch cleared for %s after leaving %s %s portal%n",
                        player.getUsername(), removed.dimension(), removed.portalType());
            }
            return false;
        }

        PortalExitLatch latch = exitLatches.get(playerId);
        if (config.portalTransferRequireExitAfterTransfer && latch != null) {
            String normalizedSource = MeshDimension.normalize(sourceDimension);
            if (latch.dimension().equals(normalizedSource) && latch.portalType().equals(contact.portalType())) {
                // Do not bounce back while the player is still inside the destination portal
                // volume. The latch is cleared as soon as a non-portal move is observed,
                // even during the duplicate-transfer cooldown above.
                if (config.portalPreviewDebug) {
                    System.out.printf(Locale.ROOT,
                            "[gateway] portal transfer ignored for %s: waiting for exit from %s %s portal%n",
                            player.getUsername(), latch.dimension(), latch.portalType());
                }
                return false;
            }
            exitLatches.remove(playerId);
        }

        long cooldown = Math.max(0L, config.portalTransferCooldownMillis);
        long last = lastTransferMillis.getOrDefault(playerId, 0L);
        if (now - last < cooldown) {
            if (config.portalPreviewDebug) {
                System.out.printf(Locale.ROOT,
                        "[gateway] portal transfer ignored for %s: duplicate cooldown %dms remaining%n",
                        player.getUsername(), cooldown - (now - last));
            }
            return false;
        }

        long warmupMillis = warmupMillis(player, contact.portalType());
        String portalKey = sourceDimension + "|" + contact.targetDimension() + "|" + contact.portalFrameKey() + "|" + next.blockX() + "|" + next.blockY() + "|" + next.blockZ();
        PortalWarmup warmup = warmups.get(playerId);
        if (warmup == null || !warmup.portalKey().equals(portalKey)) {
            warmup = new PortalWarmup(portalKey, now);
            warmups.put(playerId, warmup);
        }

        long elapsed = now - warmup.startedAtMillis();
        if (elapsed < warmupMillis) {
            long remaining = Math.max(0L, warmupMillis - elapsed);
            if (remaining > 250L) {
                player.sendActionBar(Component.text("ServerMesh portal charging: " + ((remaining + 999L) / 1000L) + "s"));
            }
            return false;
        }

        return transfer(player, sourceDimension, contact.targetDimension(), contact.portalType(), next,
                contact.sourceNormalX(), contact.sourceNormalZ(), contact.sourcePortalAxis(), contact.sourceFrame());
    }

    public void playerLeft(Player player) {
        if (player != null) {
            warmups.remove(player.getUuid());
            lastTransferMillis.remove(player.getUuid());
            previewManager.clear(player);
            exitLatches.remove(player.getUuid());
        }
    }

    private PortalContact detectPortal(String sourceDimension, Pos position) {
        String source = MeshDimension.normalize(sourceDimension);
        Block feet = blockAt(source, position.blockX(), position.blockY(), position.blockZ());
        Block head = blockAt(source, position.blockX(), position.blockY() + 1, position.blockZ());
        String feetKey = key(feet);
        String headKey = key(head);

        if (config.netherPortalTransferEnabled && (isNetherPortal(feetKey) || isNetherPortal(headKey))) {
            Block portalBlock = isNetherPortal(feetKey) ? feet : head;
            int portalY = isNetherPortal(feetKey) ? position.blockY() : position.blockY() + 1;
            PortalFrameGeometry.Frame frame = PortalFrameGeometry.collectNetherPortalFrame(
                    position.blockX(), portalY, position.blockZ(), PortalFrameGeometry.axisFromBlock(portalBlock),
                    (x, y, z) -> blockAt(source, x, y, z));
            PortalFrameGeometry.Normal sourceNormal = transferNormalFor(frame, position);
            if (MeshDimension.OVERWORLD.equals(source)) {
                return new PortalContact("nether", MeshDimension.NETHER, sourceNormal.dx(), sourceNormal.dz(), frame.axisKey(), frame.key(), frame);
            }
            if (MeshDimension.NETHER.equals(source)) {
                return new PortalContact("nether", MeshDimension.OVERWORLD, sourceNormal.dx(), sourceNormal.dz(), frame.axisKey(), frame.key(), frame);
            }
            return null;
        }

        if (config.endPortalTransferEnabled && (isEndPortal(feetKey) || isEndPortal(headKey))) {
            if (MeshDimension.END.equals(source)) {
                return new PortalContact("end", MeshDimension.OVERWORLD, 0, 0, "", "end", null);
            }
            return new PortalContact("end", MeshDimension.END, 0, 0, "", "end", null);
        }

        return null;
    }

    private boolean transfer(Player player, String sourceDimension, String targetDimension, String portalType, Pos sourcePosition,
                             int sourceNormalX, int sourceNormalZ, String sourcePortalAxis, PortalFrameGeometry.Frame sourceFrame) {
        String source = MeshDimension.normalize(sourceDimension);
        String target = MeshDimension.normalize(targetDimension);
        if (source.equals(target)) {
            return false;
        }

        if (config.requirePortalTargetDimensionShard && directory.shards(target).isEmpty()) {
            player.sendActionBar(Component.text("ServerMesh portal target unavailable: no shard configured for " + target));
            warmups.remove(player.getUuid());
            return false;
        }

        Pos requestedTargetPosition = targetPosition(source, target, portalType, sourcePosition);
        Optional<ShardRoute> requestedTargetOwner = directory.ownerForBlockIfInBounds(target, requestedTargetPosition.x(), requestedTargetPosition.z());
        if (requestedTargetOwner.isEmpty()) {
            player.sendActionBar(Component.text("ServerMesh portal target unavailable: no shard owns "
                    + target + " at " + requestedTargetPosition.blockX() + "," + requestedTargetPosition.blockZ()));
            warmups.remove(player.getUuid());
            return false;
        }
        ShardRoute targetOwner = requestedTargetOwner.get();
        if (healthMonitor.isUnavailable(targetOwner.shardId())) {
            player.sendActionBar(Component.text("ServerMesh portal target shard unavailable: "
                    + targetOwner.shardId() + " (" + healthMonitor.stateName(targetOwner.shardId()) + ")"));
            warmups.remove(player.getUuid());
            return false;
        }

        Pos targetPosition;
        boolean usedPreviewResolve = false;
        try {
            PortalResolveResponse resolved;
            Optional<PortalPreviewManager.PreviewTransferTarget> previewTarget = previewManager.transferTargetFor(
                    player, source, target, portalType, contactPortalKey(sourceFrame),
                    sourceNormalX, sourceNormalZ, sourcePortalAxis);
            if (previewTarget.isPresent()) {
                PortalPreviewManager.PreviewTransferTarget hint = previewTarget.get();
                if (cachedPortalSurfaceStillPresent(target, hint.response())) {
                    targetOwner = hint.owner();
                    resolved = hint.response();
                    usedPreviewResolve = true;
                } else {
                    previewManager.invalidateTransferTarget(player);
                    if (config.portalPreviewDebug) {
                        System.out.printf(Locale.ROOT,
                                "[gateway] rejected stale portal preview transfer cache for %s: target portal surface changed or unloaded%n",
                                player.getUsername());
                    }
                    resolved = shardClient.resolvePortal(targetOwner, new PortalResolveRequest(
                            source,
                            target,
                            portalType,
                            requestedTargetPosition.x(),
                            requestedTargetPosition.y(),
                            requestedTargetPosition.z(),
                            requestedTargetPosition.yaw(),
                            requestedTargetPosition.pitch(),
                            true,
                            sourceNormalX,
                            sourceNormalZ,
                            sourcePortalAxis
                    ));
                }
            } else {
                resolved = shardClient.resolvePortal(targetOwner, new PortalResolveRequest(
                        source,
                        target,
                        portalType,
                        requestedTargetPosition.x(),
                        requestedTargetPosition.y(),
                        requestedTargetPosition.z(),
                        requestedTargetPosition.yaw(),
                        requestedTargetPosition.pitch(),
                        true,
                        sourceNormalX,
                        sourceNormalZ,
                        sourcePortalAxis
                ));
            }
            if (!resolved.ok()) {
                player.sendActionBar(Component.text("ServerMesh portal denied by " + targetOwner.shardId() + ": " + resolved.message()));
                warmups.remove(player.getUuid());
                return false;
            }
            target = MeshDimension.normalize(resolved.dimension());
            Pos resolvedPosition = new Pos(resolved.x(), resolved.y(), resolved.z(), resolved.yaw(), resolved.pitch());
            targetPosition = portalRelativeTargetPosition(sourcePosition, sourceFrame, resolved, resolvedPosition,
                    sourceNormalX, sourceNormalZ);
            Optional<ShardRoute> resolvedOwner = directory.ownerForBlockIfInBounds(target, targetPosition.x(), targetPosition.z());
            if (resolvedOwner.isEmpty()) {
                player.sendActionBar(Component.text("ServerMesh portal target rejected: resolved position is outside configured shard bounds"));
                warmups.remove(player.getUuid());
                return false;
            }
            targetOwner = resolvedOwner.get();
            if (healthMonitor.isUnavailable(targetOwner.shardId())) {
                player.sendActionBar(Component.text("ServerMesh portal target shard unavailable: "
                        + targetOwner.shardId() + " (" + healthMonitor.stateName(targetOwner.shardId()) + ")"));
                warmups.remove(player.getUuid());
                return false;
            }
        } catch (Exception e) {
            player.sendActionBar(Component.text("ServerMesh portal target resolve failed: " + e.getMessage()));
            warmups.remove(player.getUuid());
            return false;
        }

        UUID playerId = player.getUuid();
        try {
            streamer.clear(playerId);
            InstanceContainer targetInstance = instances.instance(target);
            preloadTransferChunks(targetOwner, targetInstance, targetPosition);

            // The preview is client-only. Clear it before the real dimension switch so old fake
            // blocks are not left in the source dimension client view.
            previewManager.clear(player);
            // Demote/shadow cleanup must use the old dimension snapshot. Then switch the mesh
            // dimension and attach to the target dimension instance before promoting authority.
            authorityRouter.playerLeft(player);
            playerDimensions.setDimension(player, target);
            player.setInstance(targetInstance, targetPosition).join();
            authorityRouter.playerJoined(player, targetPosition);
            // Start the normal view-distance stream after the attach so the portal crossing is not
            // delayed by a full-radius target window load. The center chunk has already been asked
            // for above, and the rest continues asynchronously.
            streamer.update(playerId, target, targetPosition, "portal-transfer");
            persistenceStore.saveNow(player, targetOwner.shardId(), target, "portal-" + portalType);
            lastTransferMillis.put(playerId, System.currentTimeMillis());
            warmups.remove(playerId);
            if (config.portalTransferRequireExitAfterTransfer) {
                exitLatches.put(playerId, new PortalExitLatch(target, portalType, System.currentTimeMillis()));
            } else {
                exitLatches.remove(playerId);
            }
            if (!config.playerStatusTitlesEnabled) player.sendMessage(Component.text("ServerMesh portal transfer: " + source + " -> " + target
                    + " via " + targetOwner.shardId()));
            System.out.printf(Locale.ROOT,
                    "[gateway] portal transfer %s %s -> %s at %.2f %.2f %.2f -> %.2f %.2f %.2f shard=%s resolve=%s%n",
                    player.getUsername(), source, target,
                    sourcePosition.x(), sourcePosition.y(), sourcePosition.z(),
                    targetPosition.x(), targetPosition.y(), targetPosition.z(), targetOwner.shardId(),
                    usedPreviewResolve ? "preview-cache" : "direct-resolve");
            return true;
        } catch (Exception e) {
            // Fail closed: keep the player in the source dimension and do not mutate Paper state
            // beyond the old authority demotion if the target attach failed after demotion.
            player.sendMessage(Component.text("ServerMesh portal transfer failed: " + e.getMessage()));
            System.err.printf("[gateway] portal transfer failed for %s %s -> %s: %s%n",
                    player.getUsername(), source, target, e.getMessage());
            try {
                streamer.clear(playerId);
                playerDimensions.setDimension(player, source);
                InstanceContainer sourceInstance = instances.instance(source);
                if (player.getInstance() != sourceInstance) {
                    player.setInstance(sourceInstance, sourcePosition).join();
                } else {
                    player.teleport(sourcePosition);
                }
                authorityRouter.playerJoined(player, sourcePosition);
            } catch (Throwable rollback) {
                System.err.printf("[gateway] portal rollback failed for %s: %s%n", player.getUsername(), rollback.getMessage());
            }
            warmups.remove(playerId);
            exitLatches.remove(playerId);
            lastTransferMillis.put(playerId, System.currentTimeMillis());
            return true;
        }
    }

    /**
     * Fast portal preload path:
     *  1. ask the target Paper shard to prewarm the destination area,
     *  2. optionally wait a very small configured amount,
     *  3. request only the center gateway chunk with a short timeout,
     *  4. continue the surrounding radius in the background unless blocking preload is explicitly enabled.
     */
    private void preloadTransferChunks(ShardRoute targetOwner, InstanceContainer targetInstance, Pos targetPosition) {
        int radius = Math.max(0, config.portalTransferPreloadRadiusChunks);
        int centerChunkX = targetPosition.chunkX();
        int centerChunkZ = targetPosition.chunkZ();

        try {
            shardClient.prewarm(targetOwner, new PrewarmChunksRequest(targetOwner.dimension(), targetPosition.x(), targetPosition.z(), radius));
        } catch (Throwable error) {
            System.err.printf(Locale.ROOT,
                    "[gateway] portal transfer target prewarm request to %s failed: %s%n",
                    targetOwner.shardId(), error.getMessage());
        }

        long waitMillis = Math.max(0L, config.portalTransferPreloadWaitMillis);
        if (waitMillis > 0L) {
            try {
                Thread.sleep(waitMillis);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        if (config.portalTransferInvalidateTargetShardBeforePreload) {
            try {
                int invalidated = shardClient.invalidateShard(targetOwner.shardId());
                if (config.portalPreviewDebug) {
                    System.out.printf(Locale.ROOT,
                            "[gateway] portal transfer invalidated %d cached chunks for %s before preload%n",
                            invalidated, targetOwner.shardId());
                }
            } catch (Throwable ignored) {
                // Cache invalidation is best-effort; direct snapshot requests below still try to load fresh terrain.
            }
        }

        preloadTransferCenterChunk(targetInstance, targetOwner, centerChunkX, centerChunkZ);

        if (config.portalTransferBlockingPreloadEnabled) {
            preloadTransferChunkRangeBlocking(targetOwner, targetInstance, centerChunkX, centerChunkZ, radius);
        } else if (config.portalTransferBackgroundPreloadEnabled && radius > 0) {
            preloadTransferChunkRangeInBackground(targetOwner, targetInstance, centerChunkX, centerChunkZ, radius);
        }
    }

    private void preloadTransferCenterChunk(InstanceContainer targetInstance, ShardRoute targetOwner, int chunkX, int chunkZ) {
        Optional<ShardRoute> strictOwner = directory.ownerForChunkIfInBounds(targetOwner.dimension(), chunkX, chunkZ);
        if (strictOwner.isEmpty() || !strictOwner.get().shardId().equals(targetOwner.shardId())) {
            return;
        }
        long timeoutMillis = Math.max(0L, config.portalTransferCenterChunkLoadTimeoutMillis);
        try {
            if (timeoutMillis <= 0L) {
                targetInstance.loadChunk(chunkX, chunkZ);
                return;
            }
            targetInstance.loadChunk(chunkX, chunkZ).get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (Throwable error) {
            if (error instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (config.portalPreviewDebug) {
                System.err.printf(Locale.ROOT,
                        "[gateway] portal transfer center chunk %d,%d from %s was not ready within %dms: %s%n",
                        chunkX, chunkZ, targetOwner.shardId(), timeoutMillis, error.getMessage());
            }
        }
    }

    private void preloadTransferChunkRangeBlocking(ShardRoute targetOwner, InstanceContainer targetInstance,
                                                   int centerChunkX, int centerChunkZ, int radius) {
        for (int cx = centerChunkX - radius; cx <= centerChunkX + radius; cx++) {
            for (int cz = centerChunkZ - radius; cz <= centerChunkZ + radius; cz++) {
                int chunkX = cx;
                int chunkZ = cz;
                Optional<ShardRoute> strictOwner = directory.ownerForChunkIfInBounds(targetOwner.dimension(), chunkX, chunkZ);
                if (strictOwner.isEmpty() || !strictOwner.get().shardId().equals(targetOwner.shardId())) {
                    continue;
                }
                try {
                    shardClient.chunkSnapshot(targetOwner, chunkX, chunkZ);
                    unloadChunkIfLoaded(targetInstance, chunkX, chunkZ);
                    targetInstance.loadChunk(chunkX, chunkZ).join();
                } catch (Throwable error) {
                    System.err.printf(Locale.ROOT,
                            "[gateway] portal transfer preload chunk %d,%d from %s failed: %s%n",
                            chunkX, chunkZ, targetOwner.shardId(), error.getMessage());
                }
            }
        }
    }

    private void preloadTransferChunkRangeInBackground(ShardRoute targetOwner, InstanceContainer targetInstance,
                                                       int centerChunkX, int centerChunkZ, int radius) {
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            for (int cx = centerChunkX - radius; cx <= centerChunkX + radius; cx++) {
                for (int cz = centerChunkZ - radius; cz <= centerChunkZ + radius; cz++) {
                    int chunkX = cx;
                    int chunkZ = cz;
                    Optional<ShardRoute> strictOwner = directory.ownerForChunkIfInBounds(targetOwner.dimension(), chunkX, chunkZ);
                    if (strictOwner.isEmpty() || !strictOwner.get().shardId().equals(targetOwner.shardId())) {
                        continue;
                    }
                    try {
                        shardClient.chunkSnapshot(targetOwner, chunkX, chunkZ);
                    } catch (Throwable error) {
                        if (config.portalPreviewDebug) {
                            System.err.printf(Locale.ROOT,
                                    "[gateway] portal transfer background snapshot %d,%d from %s failed: %s%n",
                                    chunkX, chunkZ, targetOwner.shardId(), error.getMessage());
                        }
                        continue;
                    }
                    targetInstance.scheduleNextTick(inst -> inst.loadChunk(chunkX, chunkZ).exceptionally(error -> {
                        if (config.portalPreviewDebug) {
                            System.err.printf(Locale.ROOT,
                                    "[gateway] portal transfer background loadChunk %s %d,%d failed: %s%n",
                                    targetOwner.dimension(), chunkX, chunkZ, error.getMessage());
                        }
                        return null;
                    }));
                }
            }
        });
    }

    private void unloadChunkIfLoaded(InstanceContainer targetInstance, int chunkX, int chunkZ) {
        try {
            java.lang.reflect.Method unload = targetInstance.getClass().getMethod("unloadChunk", int.class, int.class);
            Object result = unload.invoke(targetInstance, chunkX, chunkZ);
            if (result instanceof java.util.concurrent.CompletionStage<?> stage) {
                stage.toCompletableFuture().join();
            }
        } catch (NoSuchMethodException ignored) {
            // Some Minestom builds do not expose unloadChunk here; loadChunk will use the best available state.
        } catch (Throwable ignored) {
            // The chunk may not be loaded yet, which is fine.
        }
    }

    private Pos targetPosition(String sourceDimension, String targetDimension, String portalType, Pos sourcePosition) {
        if ("end".equals(portalType) && MeshDimension.OVERWORLD.equals(MeshDimension.normalize(targetDimension))) {
            return new Pos(config.spawnX, config.spawnY, config.spawnZ, sourcePosition.yaw(), sourcePosition.pitch());
        }
        double targetX = PortalCoordinateMapper.mapX(sourceDimension, targetDimension, sourcePosition.x());
        double targetZ = PortalCoordinateMapper.mapZ(sourceDimension, targetDimension, sourcePosition.z());
        double targetY = Math.max(config.portalTargetMinY, Math.min(config.portalTargetMaxY, sourcePosition.y()));
        return new Pos(targetX, targetY, targetZ, sourcePosition.yaw(), sourcePosition.pitch());
    }

    /**
     * Preserve the player's sub-block position inside the source portal aperture instead
     * of accepting Paper's safe landing center as the final pose. Paper still resolves
     * the authoritative destination portal and side; the gateway only remaps the
     * player within that resolved portal surface.
     */
    private Pos portalRelativeTargetPosition(Pos sourcePosition,
                                             PortalFrameGeometry.Frame sourceFrame,
                                             PortalResolveResponse resolved,
                                             Pos fallback,
                                             int sourceNormalX,
                                             int sourceNormalZ) {
        if (sourcePosition == null || sourceFrame == null || resolved == null || fallback == null || !resolved.hasPortalSurface()) {
            return fallback;
        }
        String targetAxis = resolved.portalAxis() == null ? "" : resolved.portalAxis().toLowerCase(Locale.ROOT);
        if (!"x".equals(targetAxis) && !"z".equals(targetAxis)) {
            return fallback;
        }

        int[] targetNormal = preferredTargetNormalForDirection(sourceFrame.axis(), targetAxis,
                sourceNormalX, sourceNormalZ, resolved.portalNormalX(), resolved.portalNormalZ(), sourcePosition.yaw());
        int targetNormalX = targetNormal[0];
        int targetNormalZ = targetNormal[1];
        double sourceLateral = sourceFrame.axis() == PortalFrameGeometry.Axis.X ? sourcePosition.x() : sourcePosition.z();
        double sourceWidth = Math.max(1.0D, sourceFrame.maxLateral() - sourceFrame.minLateral() + 1.0D);
        double sourceLateralFraction = (sourceLateral - sourceFrame.minLateral()) / sourceWidth;

        double targetWidth = Math.max(1.0D, resolved.portalMaxLateral() - resolved.portalMinLateral() + 1.0D);
        double targetLateral = resolved.portalMinLateral() + sourceLateralFraction * targetWidth;
        targetLateral = clamp(targetLateral, resolved.portalMinLateral() + 0.20D, resolved.portalMaxLateral() + 0.80D);

        double sourceHeight = Math.max(1.0D, sourceFrame.maxY() - sourceFrame.minY() + 1.0D);
        double sourceVerticalFraction = (sourcePosition.y() - sourceFrame.minY()) / sourceHeight;
        double targetHeight = Math.max(1.0D, resolved.portalMaxY() - resolved.portalMinY() + 1.0D);
        double targetY = resolved.portalMinY() + sourceVerticalFraction * targetHeight;
        targetY = clamp(targetY, resolved.portalMinY(), Math.max(resolved.portalMinY(), resolved.portalMaxY() - 0.05D));

        double targetX = fallback.x();
        double targetZ = fallback.z();
        if ("x".equals(targetAxis)) {
            targetX = targetLateral;
            if (targetNormalZ != 0) {
                double planeZ = resolved.portalCenterZ() + 0.5D;
                targetZ = planeZ + targetNormalZ * Math.max(0.70D, Math.abs(fallback.z() - planeZ));
            }
        } else {
            targetZ = targetLateral;
            if (targetNormalX != 0) {
                double planeX = resolved.portalCenterX() + 0.5D;
                targetX = planeX + targetNormalX * Math.max(0.70D, Math.abs(fallback.x() - planeX));
            }
        }

        float targetYaw = transformedPortalYaw(sourcePosition, sourceFrame, targetAxis,
                sourceNormalX, sourceNormalZ, targetNormalX, targetNormalZ, fallback.yaw());
        return new Pos(targetX, targetY, targetZ, targetYaw, sourcePosition.pitch());
    }

    /**
     * Pick the target face that represents the same through-portal side the player
     * entered from. Paper still resolves/creates the authoritative destination
     * portal and gives us a safe fallback pose, but the gateway should not rotate
     * the player to an arbitrary safe-side normal when the player clearly walked
     * toward a target-side object visible through the preview.
     */
    private int[] preferredTargetNormalForDirection(PortalFrameGeometry.Axis sourceAxis,
                                                    String targetAxis,
                                                    int sourceNormalX,
                                                    int sourceNormalZ,
                                                    int resolvedNormalX,
                                                    int resolvedNormalZ,
                                                    float sourceYaw) {
        int fallbackX = clampNormal(resolvedNormalX);
        int fallbackZ = clampNormal(resolvedNormalZ);
        if ("x".equals(targetAxis)) {
            if (sourceAxis == PortalFrameGeometry.Axis.X && sourceNormalZ != 0) {
                return new int[] { 0, clampNormal(sourceNormalZ) };
            }
            if (fallbackZ != 0) {
                return new int[] { 0, fallbackZ };
            }
            double[] look = yawVector(sourceYaw);
            return new int[] { 0, look[1] >= 0.0D ? 1 : -1 };
        }
        if ("z".equals(targetAxis)) {
            if (sourceAxis == PortalFrameGeometry.Axis.Z && sourceNormalX != 0) {
                return new int[] { clampNormal(sourceNormalX), 0 };
            }
            if (fallbackX != 0) {
                return new int[] { fallbackX, 0 };
            }
            double[] look = yawVector(sourceYaw);
            return new int[] { look[0] >= 0.0D ? 1 : -1, 0 };
        }
        return new int[] { fallbackX, fallbackZ };
    }

    /**
     * Preserve the player's look/travel intent through the portal instead of only
     * snapping yaw to the destination normal. The source look vector is decomposed
     * into source portal-local normal/lateral components, then rebuilt in the
     * target portal basis. Straight-through movement therefore keeps pointing at
     * the target-side object the player was walking toward, and shallow angles keep
     * their left/right bias.
     */
    private float transformedPortalYaw(Pos sourcePosition,
                                       PortalFrameGeometry.Frame sourceFrame,
                                       String targetAxis,
                                       int sourceNormalX,
                                       int sourceNormalZ,
                                       int targetNormalX,
                                       int targetNormalZ,
                                       float fallbackYaw) {
        if (sourcePosition == null || sourceFrame == null) {
            return yawForNormal(targetNormalX, targetNormalZ, fallbackYaw);
        }
        double[] sourceLook = yawVector(sourcePosition.yaw());
        double sourceNx = clampNormal(sourceNormalX);
        double sourceNz = clampNormal(sourceNormalZ);
        if (sourceNx == 0.0D && sourceNz == 0.0D) {
            PortalFrameGeometry.Normal normal = transferNormalFor(sourceFrame, sourcePosition);
            sourceNx = normal.dx();
            sourceNz = normal.dz();
        }
        double sourceLx = sourceFrame.axis() == PortalFrameGeometry.Axis.X ? 1.0D : 0.0D;
        double sourceLz = sourceFrame.axis() == PortalFrameGeometry.Axis.Z ? 1.0D : 0.0D;
        double targetLx = "x".equals(targetAxis) ? 1.0D : 0.0D;
        double targetLz = "z".equals(targetAxis) ? 1.0D : 0.0D;
        double targetNx = clampNormal(targetNormalX);
        double targetNz = clampNormal(targetNormalZ);
        if (targetNx == 0.0D && targetNz == 0.0D) {
            return fallbackYaw;
        }

        double through = sourceLook[0] * sourceNx + sourceLook[1] * sourceNz;
        double lateral = sourceLook[0] * sourceLx + sourceLook[1] * sourceLz;
        // If the current packet already puts the player slightly beyond the source
        // plane, the raw dot can go negative for a tick. Keep the intended
        // through-portal direction rather than turning the player around.
        through = Math.max(0.05D, Math.abs(through));

        double targetX = targetNx * through + targetLx * lateral;
        double targetZ = targetNz * through + targetLz * lateral;
        if (Math.abs(targetX) < 0.0001D && Math.abs(targetZ) < 0.0001D) {
            return yawForNormal(targetNormalX, targetNormalZ, fallbackYaw);
        }
        return yawFromVector(targetX, targetZ);
    }

    private static String contactPortalKey(PortalFrameGeometry.Frame sourceFrame) {
        return sourceFrame == null ? "" : sourceFrame.key();
    }

    private static double[] yawVector(float yawDegrees) {
        double yaw = Math.toRadians(yawDegrees);
        return new double[] { -Math.sin(yaw), Math.cos(yaw) };
    }

    private static float yawFromVector(double x, double z) {
        return normalizeYaw((float) Math.toDegrees(Math.atan2(-x, z)));
    }

    private static float normalizeYaw(float yaw) {
        while (yaw <= -180.0F) {
            yaw += 360.0F;
        }
        while (yaw > 180.0F) {
            yaw -= 360.0F;
        }
        return yaw;
    }

    private static int clampNormal(int value) {
        return Integer.compare(value, 0);
    }

    private PortalFrameGeometry.Normal transferNormalFor(PortalFrameGeometry.Frame frame, Pos position) {
        if (frame == null || position == null) {
            return PortalFrameGeometry.Normal.POSITIVE_Z;
        }
        double yaw = Math.toRadians(position.yaw());
        double lookX = -Math.sin(yaw);
        double lookZ = Math.cos(yaw);
        if (frame.axis() == PortalFrameGeometry.Axis.X && Math.abs(lookZ) >= 0.20D) {
            return lookZ >= 0.0D ? PortalFrameGeometry.Normal.POSITIVE_Z : PortalFrameGeometry.Normal.NEGATIVE_Z;
        }
        if (frame.axis() == PortalFrameGeometry.Axis.Z && Math.abs(lookX) >= 0.20D) {
            return lookX >= 0.0D ? PortalFrameGeometry.Normal.POSITIVE_X : PortalFrameGeometry.Normal.NEGATIVE_X;
        }
        return frame.normalBehind(position.x(), position.z());
    }

    private float yawForNormal(int normalX, int normalZ, float fallbackYaw) {
        if (normalX > 0) {
            return -90.0F;
        }
        if (normalX < 0) {
            return 90.0F;
        }
        if (normalZ > 0) {
            return 0.0F;
        }
        if (normalZ < 0) {
            return 180.0F;
        }
        return fallbackYaw;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private long warmupMillis(Player player, String portalType) {
        if ("end".equals(portalType)) {
            return Math.max(0L, config.endPortalWarmupMillis);
        }
        if (player.getGameMode() == GameMode.CREATIVE) {
            return Math.max(0L, config.netherPortalCreativeWarmupMillis);
        }
        return Math.max(0L, config.netherPortalWarmupMillis);
    }



    /**
     * A preview resolve is only reusable while the exact Paper-reported target aperture still
     * exists in the gateway target instance. Test portals are often broken/recreated while the
     * five-second preview hint is alive; without this guard a player can be sent to the old pair.
     */
    private boolean cachedPortalSurfaceStillPresent(String targetDimension, PortalResolveResponse response) {
        if (response == null || !response.ok() || !response.hasPortalSurface()) {
            return false;
        }
        String axis = response.portalAxis();
        if (!"x".equals(axis) && !"z".equals(axis)) {
            return false;
        }
        if (response.portalMaxY() < response.portalMinY()
                || response.portalMaxLateral() < response.portalMinLateral()) {
            return false;
        }
        int checked = 0;
        for (int y = response.portalMinY(); y <= response.portalMaxY(); y++) {
            for (int lateral = response.portalMinLateral(); lateral <= response.portalMaxLateral(); lateral++) {
                int x = "x".equals(axis) ? lateral : response.portalCenterX();
                int z = "z".equals(axis) ? lateral : response.portalCenterZ();
                if (!isNetherPortal(key(blockAt(targetDimension, x, y, z)))) {
                    return false;
                }
                checked++;
            }
        }
        return checked > 0;
    }

    private Block blockAt(String dimension, int x, int y, int z) {
        try {
            return instances.instance(dimension).getBlock(x, y, z, Condition.NONE);
        } catch (Throwable ignored) {
            return Block.AIR;
        }
    }

    private static boolean isNetherPortal(String key) {
        return "minecraft:nether_portal".equals(key);
    }

    private static boolean isEndPortal(String key) {
        return "minecraft:end_portal".equals(key);
    }

    private static String key(Block block) {
        if (block == null || block.isAir() || block.key() == null) {
            return "minecraft:air";
        }
        return block.key().asString().toLowerCase(Locale.ROOT);
    }

    private record PortalContact(String portalType, String targetDimension, int sourceNormalX, int sourceNormalZ, String sourcePortalAxis, String portalFrameKey, PortalFrameGeometry.Frame sourceFrame) {}

    private record PortalWarmup(String portalKey, long startedAtMillis) {}

    private record PortalExitLatch(String dimension, String portalType, long transferredAtMillis) {}
}
