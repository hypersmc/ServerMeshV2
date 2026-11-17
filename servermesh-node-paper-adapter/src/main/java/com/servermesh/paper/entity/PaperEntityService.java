package com.servermesh.paper.entity;

import com.servermesh.common.entity.EntityDelta;
import com.servermesh.common.entity.EntityInteractionRequest;
import com.servermesh.common.entity.EntityInteractionResponse;
import com.servermesh.common.entity.EntityStreamRequest;
import com.servermesh.common.entity.EntityStreamResponse;
import com.servermesh.common.entity.EntityTransferRequest;
import com.servermesh.common.entity.EntityTransferResponse;
import com.servermesh.common.entity.MeshEntitySnapshot;
import com.servermesh.nodeapi.MeshNodeEndpoints;
import com.servermesh.nodeapi.transport.PersistentNodeStatusClient;
import com.servermesh.paper.config.PaperNodeConfig;
import com.servermesh.paper.item.PaperItemStackCodec;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Damageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Owns Paper-side entity snapshots, imports/exports, interactions, item drop deltas,
 * and the live entity delta stream.
 */
public final class PaperEntityService {
    private final Plugin plugin;
    private final Supplier<PaperNodeConfig> configSupplier;
    private final Supplier<World> worldSupplier;
    private final Supplier<PersistentNodeStatusClient> transportSupplier;
    private final Consumer<ChunkTouch> chunkToucher;
    private final AtomicLong entityDeltaSequence = new AtomicLong();

    private final Map<String, UUID> meshEntityToBukkitUuid = new ConcurrentHashMap<>();
    private final Map<String, EntityDeltaState> liveEntityDeltaState = new ConcurrentHashMap<>();

    public PaperEntityService(
            Plugin plugin,
            Supplier<PaperNodeConfig> configSupplier,
            Supplier<World> worldSupplier,
            Supplier<PersistentNodeStatusClient> transportSupplier,
            Consumer<ChunkTouch> chunkToucher
    ) {
        this.plugin = plugin;
        this.configSupplier = configSupplier;
        this.worldSupplier = worldSupplier;
        this.transportSupplier = transportSupplier;
        this.chunkToucher = chunkToucher;
    }

    public long sequence() {
        return entityDeltaSequence.get();
    }

    public int trackedEntityCount() {
        return meshEntityToBukkitUuid.size();
    }

    public int liveTrackedCount() {
        return liveEntityDeltaState.size();
    }

    public void startLiveEntityDeltaStream() {
        PaperNodeConfig config = config();
        if (!config.liveEntityDeltasEnabled) {
            return;
        }
        long interval = Math.max(1L, config.liveEntityDeltaIntervalTicks);
        Bukkit.getScheduler().runTaskTimer(plugin, this::publishLiveEntityDeltas, interval, interval);
    }

    public EntityStreamResponse entitiesNear(EntityStreamRequest request) {
        PaperNodeConfig config = config();
        if (!config.streamPaperEntities) {
            return new EntityStreamResponse(config.shardId, config.dimension, List.of());
        }
        World world = world();
        touch(request.centerX(), request.centerZ(), "entities-near");
        Location center = new Location(world, request.centerX(), request.centerY(), request.centerZ());
        double radiusSq = request.radiusBlocks() * request.radiusBlocks();
        List<MeshEntitySnapshot> snapshots = new ArrayList<>();
        for (Entity entity : world.getNearbyEntities(center, request.radiusBlocks(), request.radiusBlocks(), request.radiusBlocks())) {
            if (!entity.isValid() || entity.isDead()) continue;
            if (!config.ownsBlockStrict(entity.getLocation().getX(), entity.getLocation().getZ())) continue;
            if (entity.getLocation().distanceSquared(center) > radiusSq) continue;
            snapshots.add(snapshotEntity(entity, meshIdFor(entity)));
        }
        snapshots.sort(Comparator.comparing(MeshEntitySnapshot::entityId));
        return new EntityStreamResponse(config.shardId, config.dimension, snapshots);
    }

    public EntityInteractionResponse interactEntity(EntityInteractionRequest request) {
        PaperNodeConfig config = config();
        Entity entity = findEntity(request.entityId());
        if (entity == null || !entity.isValid() || entity.isDead()) {
            return EntityInteractionResponse.removed("Paper entity no longer exists: " + request.entityId());
        }
        if (!config.ownsBlockStrict(entity.getLocation().getX(), entity.getLocation().getZ())) {
            return EntityInteractionResponse.fail("entity outside Paper shard bounds");
        }
        if (EntityInteractionRequest.PICKUP.equals(request.action())) {
            if (!(entity instanceof org.bukkit.entity.Item)) {
                return EntityInteractionResponse.fail("entity is not a dropped item: " + request.entityId());
            }
            meshEntityToBukkitUuid.values().remove(entity.getUniqueId());
            entity.remove();
            publishEntityDelta(EntityDelta.remove(config.shardId, config.dimension, entityDeltaSequence.incrementAndGet(), request.entityId(), "paper-item-pickup"));
            return EntityInteractionResponse.removed("Paper item entity picked up");
        }
        if (EntityInteractionRequest.ATTACK.equals(request.action())) {
            if (entity instanceof Damageable damageable) {
                damageable.damage(4.0D);
                if (!entity.isValid() || entity.isDead() || damageable.getHealth() <= 0.0D) {
                    meshEntityToBukkitUuid.values().remove(entity.getUniqueId());
                    return EntityInteractionResponse.removed("Paper entity killed");
                }
            }
            return EntityInteractionResponse.ok("Paper entity attacked", snapshotEntity(entity, request.entityId()));
        }
        return EntityInteractionResponse.ok("Paper entity interacted", snapshotEntity(entity, request.entityId()));
    }

    public EntityTransferResponse importEntity(EntityTransferRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.snapshot() == null || request.entityId() == null || request.entityId().isBlank()) {
            return EntityTransferResponse.fail("missing entity transfer snapshot");
        }
        MeshEntitySnapshot snapshot = request.snapshot();
        if (!config.ownsBlockStrict(snapshot.x(), snapshot.z())) {
            return EntityTransferResponse.fail("imported entity position outside Paper shard bounds");
        }
        World world = world();
        Location location = new Location(world, snapshot.x(), snapshot.y(), snapshot.z(), snapshot.yaw(), snapshot.pitch());
        Entity entity;
        if (PaperItemStackCodec.isItemEntityType(snapshot.type())) {
            ItemStack stack = PaperItemStackCodec.itemStackFromMeshPayload(snapshot.item(), snapshot.itemAmount(), snapshot.itemStackData());
            if (stack == null || stack.getType().isAir()) {
                return EntityTransferResponse.fail("imported item entity is missing a valid item material: " + snapshot.item());
            }
            org.bukkit.entity.Item item = world.dropItem(location, stack);
            item.setPickupDelay(20);
            item.setVelocity(new Vector(snapshot.velocityX(), snapshot.velocityY(), snapshot.velocityZ()));
            entity = item;
        } else {
            EntityType type = PaperItemStackCodec.entityTypeFromKey(snapshot.type());
            entity = world.spawnEntity(location, type);
        }
        if (snapshot.customName() != null && !snapshot.customName().isBlank()) {
            entity.customName(net.kyori.adventure.text.Component.text(ownerAwareName(snapshot.customName(), config.shardId)));
            entity.setCustomNameVisible(true);
        }
        meshEntityToBukkitUuid.put(request.entityId(), entity.getUniqueId());
        MeshEntitySnapshot imported = snapshotEntity(entity, request.entityId());
        publishEntityDelta(EntityDelta.upsert(config.shardId, entityDeltaSequence.incrementAndGet(), imported, "paper-entity-import"));
        return EntityTransferResponse.ok("Paper entity imported", imported);
    }

    public EntityTransferResponse exportEntity(EntityTransferRequest request) {
        Entity entity = findEntity(request.entityId());
        if (entity == null || !entity.isValid()) {
            return EntityTransferResponse.fail("unknown Paper entity: " + request.entityId());
        }
        MeshEntitySnapshot snapshot = snapshotEntity(entity, request.entityId());
        meshEntityToBukkitUuid.remove(request.entityId());
        entity.remove();
        return EntityTransferResponse.ok("Paper entity exported", snapshot);
    }

    public void publishItemSpawn(org.bukkit.entity.Item item) {
        PaperNodeConfig config = config();
        if (item == null || !shouldStreamPaperEntity(item)) {
            return;
        }
        String meshId = meshIdFor(item);
        meshEntityToBukkitUuid.putIfAbsent(meshId, item.getUniqueId());
        MeshEntitySnapshot snapshot = snapshotEntity(item, meshId);
        publishEntityDelta(EntityDelta.upsert(config.shardId, entityDeltaSequence.incrementAndGet(), snapshot, "paper-item-spawn"));
        liveEntityDeltaState.put(meshId, new EntityDeltaState(snapshot, entityDeltaFingerprint(snapshot), System.currentTimeMillis()));
    }

    public void scheduleNearbyItemEntityDeltas(int x, int y, int z, String reason) {
        int[] delays = {1, 3, 8};
        for (int delay : delays) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> publishNearbyItemEntityDeltas(x, y, z, reason), delay);
        }
    }

    private void publishNearbyItemEntityDeltas(int x, int y, int z, String reason) {
        Location center = new Location(world(), x + 0.5D, y + 0.5D, z + 0.5D);
        for (Entity entity : center.getWorld().getNearbyEntities(center, 2.0D, 2.0D, 2.0D)) {
            if (!(entity instanceof org.bukkit.entity.Item) || !shouldStreamPaperEntity(entity)) {
                continue;
            }
            String meshId = meshIdFor(entity);
            meshEntityToBukkitUuid.putIfAbsent(meshId, entity.getUniqueId());
            MeshEntitySnapshot snapshot = snapshotEntity(entity, meshId);
            publishEntityDelta(EntityDelta.upsert(config().shardId, entityDeltaSequence.incrementAndGet(), snapshot, reason));
            liveEntityDeltaState.put(meshId, new EntityDeltaState(snapshot, entityDeltaFingerprint(snapshot), System.currentTimeMillis()));
        }
    }

    private void publishLiveEntityDeltas() {
        PaperNodeConfig config = config();
        if (!config.liveEntityDeltasEnabled || transportSupplier.get() == null || !config.streamPaperEntities) {
            return;
        }
        World world;
        try {
            world = world();
        } catch (Exception e) {
            return;
        }

        long now = System.currentTimeMillis();
        long refreshMillis = Math.max(50L, config.liveEntityDeltaPeriodicRefreshTicks * 50L);
        double moveEpsilonSq = config.liveEntityDeltaMoveEpsilonBlocks * config.liveEntityDeltaMoveEpsilonBlocks;
        int max = Math.max(16, config.liveEntityDeltaMaxEntitiesPerTick);
        int processed = 0;
        boolean truncated = false;
        Map<String, Boolean> seen = new LinkedHashMap<>();

        for (Entity entity : world.getEntities()) {
            if (processed >= max) {
                truncated = true;
                break;
            }
            if (!shouldStreamPaperEntity(entity)) {
                continue;
            }
            String meshId = meshIdFor(entity);
            meshEntityToBukkitUuid.putIfAbsent(meshId, entity.getUniqueId());
            MeshEntitySnapshot snapshot = snapshotEntity(entity, meshId);
            EntityDeltaState previous = liveEntityDeltaState.get(meshId);
            String fingerprint = entityDeltaFingerprint(snapshot);
            boolean changed = previous == null
                    || !previous.fingerprint().equals(fingerprint)
                    || movedBeyond(previous.snapshot(), snapshot, moveEpsilonSq)
                    || now - previous.lastSentMillis() >= refreshMillis;
            if (changed) {
                publishEntityDelta(EntityDelta.upsert(config.shardId, entityDeltaSequence.incrementAndGet(), snapshot,
                        previous == null ? "paper-entity-spawn" : "paper-entity-update"));
                liveEntityDeltaState.put(meshId, new EntityDeltaState(snapshot, fingerprint, now));
            }
            seen.put(meshId, Boolean.TRUE);
            processed++;
        }

        if (!truncated) {
            for (String meshId : List.copyOf(liveEntityDeltaState.keySet())) {
                if (seen.containsKey(meshId)) {
                    continue;
                }
                liveEntityDeltaState.remove(meshId);
                meshEntityToBukkitUuid.remove(meshId);
                publishEntityDelta(EntityDelta.remove(config.shardId, config.dimension, entityDeltaSequence.incrementAndGet(), meshId, "paper-entity-remove"));
            }
        }
    }

    private boolean shouldStreamPaperEntity(Entity entity) {
        PaperNodeConfig config = config();
        if (entity == null || !entity.isValid() || entity.isDead()) {
            return false;
        }
        if (entity instanceof Player) {
            // The private CraftPlayer is represented by the gateway's mesh-player model.
            // Streaming it again as a generic entity would create a duplicate visible player.
            return false;
        }
        Location location = entity.getLocation();
        if (!config.ownsBlockStrict(location.getX(), location.getZ())) {
            return false;
        }
        return config.ownsChunkWithOverlap(location.getBlockX() >> 4, location.getBlockZ() >> 4);
    }

    private void publishEntityDelta(EntityDelta delta) {
        PaperNodeConfig config = config();
        PersistentNodeStatusClient transport = transportSupplier.get();
        if (transport == null || delta == null) {
            return;
        }
        boolean sent = transport.push(MeshNodeEndpoints.ENTITY_DELTA, delta);
        if (config.liveEntityDeltasDebug) {
            plugin.getLogger().info("entity delta " + (sent ? "sent" : "dropped") + " "
                    + delta.action() + " " + delta.entityId() + " reason=" + delta.reason());
        }
    }

    private MeshEntitySnapshot snapshotEntity(Entity entity, String meshEntityId) {
        PaperNodeConfig config = config();
        Location loc = entity.getLocation();
        String name = entity.customName() == null ? null : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(entity.customName());
        String blockState = null;
        String itemKey = null;
        int itemAmount = 0;
        String itemStackData = null;
        Vector velocity = entity.getVelocity();
        if (entity instanceof FallingBlock fallingBlock) {
            blockState = fallingBlock.getBlockData().getAsString(true);
        }
        if (entity instanceof org.bukkit.entity.Item itemEntity) {
            ItemStack stack = itemEntity.getItemStack();
            if (stack != null && !stack.getType().isAir() && stack.getAmount() > 0) {
                itemKey = stack.getType().getKey().toString();
                itemAmount = stack.getAmount();
                itemStackData = PaperItemStackCodec.encodeItemStack(stack);
            }
        }
        return new MeshEntitySnapshot(
                meshEntityId,
                config.shardId,
                config.dimension,
                entity.getType().getKey().toString(),
                loc.getX(),
                loc.getY(),
                loc.getZ(),
                loc.getYaw(),
                loc.getPitch(),
                name,
                blockState,
                itemKey,
                itemAmount,
                itemStackData,
                velocity.getX(),
                velocity.getY(),
                velocity.getZ()
        );
    }

    private String meshIdFor(Entity entity) {
        for (Map.Entry<String, UUID> entry : meshEntityToBukkitUuid.entrySet()) {
            if (entry.getValue().equals(entity.getUniqueId())) {
                return entry.getKey();
            }
        }
        return "paper:" + entity.getUniqueId();
    }

    private Entity findEntity(String meshEntityId) {
        if (meshEntityId == null || meshEntityId.isBlank()) return null;
        UUID uuid = meshEntityToBukkitUuid.get(meshEntityId);
        if (uuid == null && meshEntityId.startsWith("paper:")) {
            try {
                uuid = UUID.fromString(meshEntityId.substring("paper:".length()));
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        return uuid == null ? null : Bukkit.getEntity(uuid);
    }

    private PaperNodeConfig config() {
        return configSupplier.get();
    }

    private World world() {
        return worldSupplier.get();
    }

    private void touch(double x, double z, String reason) {
        if (chunkToucher != null) {
            chunkToucher.accept(new ChunkTouch(x, z, reason));
        }
    }

    private static String entityDeltaFingerprint(MeshEntitySnapshot snapshot) {
        return snapshot.type() + "|"
                + (snapshot.customName() == null ? "" : snapshot.customName()) + "|"
                + (snapshot.blockState() == null ? "" : snapshot.blockState()) + "|"
                + (snapshot.item() == null ? "" : snapshot.item()) + "|"
                + snapshot.itemAmount() + "|"
                + (snapshot.itemStackData() == null ? "" : snapshot.itemStackData());
    }

    private static boolean movedBeyond(MeshEntitySnapshot previous, MeshEntitySnapshot next, double epsilonSq) {
        double dx = previous.x() - next.x();
        double dy = previous.y() - next.y();
        double dz = previous.z() - next.z();
        return dx * dx + dy * dy + dz * dz > epsilonSq;
    }

    private static String ownerAwareName(String customName, String shardId) {
        if (customName == null || customName.isBlank()) return customName;
        return customName
                .replaceFirst("(?i)^(west|east) shard ", shardId + " shard ")
                .replaceFirst("(?i)^shard [^ ]+ ", "shard " + shardId + " ");
    }

    public record ChunkTouch(double x, double z, String reason) {}

    private record EntityDeltaState(MeshEntitySnapshot snapshot, String fingerprint, long lastSentMillis) {}
}
