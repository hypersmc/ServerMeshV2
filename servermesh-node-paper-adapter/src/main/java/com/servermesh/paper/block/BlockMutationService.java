package com.servermesh.paper.block;

import com.servermesh.common.blockentity.BlockEntityDelta;
import com.servermesh.common.world.BlockMutationRequest;
import com.servermesh.common.world.BlockMutationResponse;
import com.servermesh.common.world.BlockDelta;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.paper.config.PaperNodeConfig;
import com.servermesh.paper.event.ServerMeshBlockMutationEvent;
import com.servermesh.paper.item.PaperItemStackCodec;

import org.bukkit.Axis;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.GameRule;
import org.bukkit.block.ShulkerBox;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.block.data.FaceAttachable;
import org.bukkit.block.data.Hangable;
import org.bukkit.block.data.Openable;
import org.bukkit.block.data.Orientable;
import org.bukkit.block.data.Powerable;
import org.bukkit.block.data.Rotatable;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Door;
import org.bukkit.block.data.type.Gate;
import org.bukkit.block.data.type.Slab;
import org.bukkit.block.data.type.Stairs;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.block.data.type.Switch;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.function.Predicate;
import java.util.function.LongSupplier;

/**
 * Handles gateway-originated block placement, breaking, and interaction mutations on Paper.
 */
public final class BlockMutationService {
    private static final long BLOCK_INTERACTION_DEDUP_MILLIS = 350L;

    private final JavaPlugin plugin;
    private final Supplier<PaperNodeConfig> configSupplier;
    private final WorldSupplier worldSupplier;
    private final ChunkToucher chunkToucher;
    private final ChunkDirtyMarker chunkDirtyMarker;
    private final ChunkSnapshotMaker chunkSnapshotMaker;
    private final BlockDeltaPublisher blockDeltaPublisher;
    private final BlockEntityDeltaPublisher blockEntityDeltaPublisher;
    private final PositionMutationCallback blockEntityRevisionRemover;
    private final PositionReasonCallback physicsResyncScheduler;
    private final PositionReasonCallback nearbyItemDeltaScheduler;
    private final BlockReasonCallback blockEntityDeltaScheduler;
    private final LongSupplier blockEntityDeltaSequence;
    private Predicate<UUID> controllingBackendPlayer = ignored -> false;
    private final Map<String, Long> recentBlockInteractions = new ConcurrentHashMap<>();
    private final Map<InteractionIdentity, Long> recentLocalInteractions = new ConcurrentHashMap<>();
    private record InteractionIdentity(UUID player, long sequence, int x, int y, int z) {}

    public BlockMutationService(JavaPlugin plugin,
                                Supplier<PaperNodeConfig> configSupplier,
                                WorldSupplier worldSupplier,
                                ChunkToucher chunkToucher,
                                ChunkDirtyMarker chunkDirtyMarker,
                                ChunkSnapshotMaker chunkSnapshotMaker,
                                BlockDeltaPublisher blockDeltaPublisher,
                                BlockEntityDeltaPublisher blockEntityDeltaPublisher,
                                PositionMutationCallback blockEntityRevisionRemover,
                                PositionReasonCallback physicsResyncScheduler,
                                PositionReasonCallback nearbyItemDeltaScheduler,
                                BlockReasonCallback blockEntityDeltaScheduler,
                                LongSupplier blockEntityDeltaSequence) {
        this.plugin = plugin;
        this.configSupplier = configSupplier;
        this.worldSupplier = worldSupplier;
        this.chunkToucher = chunkToucher;
        this.chunkDirtyMarker = chunkDirtyMarker;
        this.chunkSnapshotMaker = chunkSnapshotMaker;
        this.blockDeltaPublisher = blockDeltaPublisher;
        this.blockEntityDeltaPublisher = blockEntityDeltaPublisher;
        this.blockEntityRevisionRemover = blockEntityRevisionRemover;
        this.physicsResyncScheduler = physicsResyncScheduler;
        this.nearbyItemDeltaScheduler = nearbyItemDeltaScheduler;
        this.blockEntityDeltaScheduler = blockEntityDeltaScheduler;
        this.blockEntityDeltaSequence = blockEntityDeltaSequence;
    }

    public interface WorldSupplier { World get(); }
    public interface ChunkToucher { void touch(int chunkX, int chunkZ, String reason); }
    public interface ChunkDirtyMarker { void mark(int chunkX, int chunkZ); }
    public interface ChunkSnapshotMaker { ChunkSnapshot snapshot(int chunkX, int chunkZ); }

    /**
     * Ordinary block actions return compact authoritative block states. Live TCP block deltas update
     * Gateway's authoritative view and invalidate its chunk cache. Only a
     * through-portal preview explicitly requests a full chunk response.
     */
    private ChunkSnapshot mutationSnapshot(BlockMutationRequest request, int chunkX, int chunkZ) {
        return request.includeSnapshot() ? chunkSnapshotMaker.snapshot(chunkX, chunkZ) : null;
    }
    public interface BlockDeltaPublisher { BlockDelta publish(int blockX, int y, int blockZ, String materialKey, String reason); }
    public interface BlockEntityDeltaPublisher { void publish(BlockEntityDelta delta); }
    public interface PositionMutationCallback { void remove(int x, int y, int z); }
    public interface PositionReasonCallback { void schedule(int x, int y, int z, String reason); }
    public interface BlockReasonCallback { void schedule(org.bukkit.block.Block block, String reason); }

    private PaperNodeConfig config() { return configSupplier.get(); }
    private World world() { return worldSupplier.get(); }

    public void setControllingBackendPlayer(Predicate<UUID> resolver) {
        controllingBackendPlayer = java.util.Objects.requireNonNull(resolver);
    }

    public BlockMutationResponse mutate(BlockMutationRequest request) {
        if (request != null && BlockMutationRequest.CAPTURE_NATIVE_STATE.equals(request.action())) {
            return captureNativeState(request);
        }
        BlockMutationResponse result = mutateInternal(request);
        if (result.ok() || request == null || request.playerId() == null || request.includeSnapshot()
                || !config().dimension.equals(request.dimension())
                || !config().ownsBlockStrict(request.blockX(), request.blockZ())) return result;
        World world = world();
        // Rejections also need authoritative correction, not just an error string.
        // Never load unrelated chunks or publish outside this shard's ownership.
        List<org.bukkit.block.Block> blocks = new ArrayList<>();
        int[][] offsets = {{0,0,0},{0,1,0},{0,-1,0},{1,0,0},{-1,0,0},{0,0,1},{0,0,-1}};
        for (int[] offset : offsets) {
            int x = request.blockX() + offset[0], y = request.y() + offset[1], z = request.blockZ() + offset[2];
            if (y < world.getMinHeight() || y >= world.getMaxHeight()
                    || !config().ownsBlockStrict(x, z)
                    || !world.isChunkLoaded(Math.floorDiv(x, 16), Math.floorDiv(z, 16))) continue;
            blocks.add(world.getBlockAt(x, y, z));
        }
        if (blocks.isEmpty() || blocks.getFirst().getX() != request.blockX()
                || blocks.getFirst().getY() != request.y() || blocks.getFirst().getZ() != request.blockZ()) return result;
        return new BlockMutationResponse(false, result.message(), result.snapshot(),
                publishStates("mesh-mutation-rejected", blocks.toArray(org.bukkit.block.Block[]::new)));
    }

    /** Read final states on Paper's primary thread, with the same version fence as live deltas. */
    private BlockMutationResponse captureNativeState(BlockMutationRequest request) {
        if (request.playerId() == null || !controllingBackendPlayer.test(request.playerId())
                || !config().dimension.equals(request.dimension())
                || !config().ownsBlockStrict(request.blockX(), request.blockZ())) {
            return BlockMutationResponse.fail("native state capture requires controlling local player");
        }
        World world = world();
        var player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || player.getWorld() != world
                || player.getLocation().distanceSquared(new Location(world,
                    request.blockX() + 0.5, request.y() + 0.5, request.blockZ() + 0.5)) > 100.0) {
            return BlockMutationResponse.fail("native state capture outside player vicinity");
        }
        if (request.y() < world.getMinHeight() || request.y() >= world.getMaxHeight()
                || !world.isChunkLoaded(Math.floorDiv(request.blockX(), 16), Math.floorDiv(request.blockZ(), 16))) {
            return BlockMutationResponse.fail("native state capture target unavailable");
        }
        List<org.bukkit.block.Block> blocks = new ArrayList<>();
        int[][] offsets = {{0,0,0},{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
        for (int[] offset : offsets) {
            int x = request.blockX() + offset[0], y = request.y() + offset[1], z = request.blockZ() + offset[2];
            if (y < world.getMinHeight() || y >= world.getMaxHeight() || !config().ownsBlockStrict(x, z)
                    || !world.isChunkLoaded(Math.floorDiv(x, 16), Math.floorDiv(z, 16))) continue;
            blocks.add(world.getBlockAt(x, y, z));
        }
        return BlockMutationResponse.ok("native state captured", null,
                publishStates("mesh-native-state-capture", blocks.toArray(org.bukkit.block.Block[]::new)));
    }

    private BlockMutationResponse mutateInternal(BlockMutationRequest request) {
        if (request == null || request.playerId() == null) {
            return BlockMutationResponse.fail("missing player id");
        }
        if (!BlockMutationRequest.PLACE.equals(request.action())
                || !request.paperInventoryAuthority()) {
            return mutateWorld(request); // legacy fallback and non-placement actions
        }
        if (!"MAIN_HAND".equals(request.placementHand())
                && !"OFF_HAND".equals(request.placementHand())) {
            return BlockMutationResponse.fail("missing authoritative placement hand");
        }
        org.bukkit.entity.Player paperPlayer = Bukkit.getPlayer(request.playerId());
        if (paperPlayer == null || !paperPlayer.isOnline() || paperPlayer.getWorld() != world()) {
            return BlockMutationResponse.fail("active Paper inventory owner unavailable for placement");
        }
        org.bukkit.inventory.PlayerInventory inventory = paperPlayer.getInventory();
        boolean offHand = "OFF_HAND".equals(request.placementHand());
        ItemStack held = offHand ? inventory.getItemInOffHand() : inventory.getItemInMainHand();
        if (held == null || held.getAmount() <= 0 || !held.getType().isBlock()
                || held.getType().isAir()) {
            paperPlayer.updateInventory();
            return BlockMutationResponse.fail("held item is empty or not a placeable block on Paper");
        }
        if (paperPlayer.getGameMode() != org.bukkit.GameMode.CREATIVE
                && paperPlayer.getGameMode() != org.bukkit.GameMode.SURVIVAL) {
            return BlockMutationResponse.fail("Paper player game mode cannot place blocks");
        }

        // Derive material from Paper's actual held item. The Gateway's shadow
        // may lag behind a creative slot edit, swap, or cursor transaction.
        String authoritativeMaterial = held.getType().key().asString();
        BlockMutationRequest realRequest = new BlockMutationRequest(
                request.playerId(), request.sequence(), request.action(), request.dimension(),
                request.blockX(), request.y(), request.blockZ(), authoritativeMaterial,
                request.blockFace(), request.playerYaw(), request.cursorX(), request.cursorY(),
                request.cursorZ(), request.insideBlock(), request.dropItems(),
                request.includeSnapshot(), request.placementHand(), true);

        BlockMutationResponse result = mutateWorld(realRequest);
        if (result.ok() && paperPlayer.getGameMode() == org.bukkit.GameMode.SURVIVAL) {
            // Only the authoritative CraftPlayer consumes the item. Gateway
            // receives the normal Paper slot update over its existing private
            // player connection; Gateway must NEVER decrement its shadow.
            if (held.getAmount() == 1) {
                if (offHand) inventory.setItemInOffHand(new ItemStack(Material.AIR));
                else inventory.setItemInMainHand(new ItemStack(Material.AIR));
            } else {
                ItemStack remaining = held.clone();
                remaining.setAmount(held.getAmount() - 1);
                if (offHand) inventory.setItemInOffHand(remaining);
                else inventory.setItemInMainHand(remaining);
            }
        }
        // Also repairs client-side ghost items after denied placement.
        paperPlayer.updateInventory();
        return result;
    }

    private BlockMutationResponse mutateWorld(BlockMutationRequest request) {
        if (request == null || request.playerId() == null) {
            return BlockMutationResponse.fail("missing player id");
        }
        if (!config().dimension.equals(request.dimension())) {
            return BlockMutationResponse.fail("wrong dimension for shard " + config().shardId + ": request=" + request.dimension() + " node=" + config().dimension);
        }
        if (!config().ownsBlockStrict(request.blockX(), request.blockZ())) {
            return BlockMutationResponse.fail("block is outside Paper shard authority bounds: " + request.blockX() + "," + request.blockZ());
        }
        World world = world();
        if (request.y() < world.getMinHeight() || request.y() >= world.getMaxHeight()) {
            return BlockMutationResponse.fail("block outside build height");
        }
        Location location = new Location(world, request.blockX(), request.y(), request.blockZ());
        int chunkX = Math.floorDiv(request.blockX(), 16);
        int chunkZ = Math.floorDiv(request.blockZ(), 16);
        chunkToucher.touch(chunkX, chunkZ, "block-mutate");

        if (BlockMutationRequest.INTERACT.equals(request.action())) {
            return interactBlock(request, world, chunkX, chunkZ);
        }

        Material material;
        if (BlockMutationRequest.BREAK.equals(request.action())) {
            material = Material.AIR;
        } else if (BlockMutationRequest.PLACE.equals(request.action())) {
            material = PaperItemStackCodec.materialFromKeyOrNull(request.block());
            if (material == null || material == Material.AIR) {
                return BlockMutationResponse.fail("unknown/invalid Paper material for mesh block key: " + request.block());
            }
        } else {
            return BlockMutationResponse.fail("unknown block action: " + request.action());
        }

        if (config().fireServerMeshBlockMutationEvent) {
            ServerMeshBlockMutationEvent event = new ServerMeshBlockMutationEvent(request.playerId(), request.action(), location, material);
            Bukkit.getPluginManager().callEvent(event);
            if (event.isCancelled()) {
                return BlockMutationResponse.fail("ServerMeshBlockMutationEvent cancelled by Paper plugin");
            }
        }

        org.bukkit.block.Block block = world.getBlockAt(request.blockX(), request.y(), request.blockZ());
        if (BlockMutationRequest.PLACE.equals(request.action()) && !isReplaceablePaper(block)) {
            return BlockMutationResponse.fail("Paper placement target is not replaceable");
        }
        if (BlockMutationRequest.BREAK.equals(request.action())) {
            return breakBlock(request, world, block, chunkX, chunkZ);
        }

        if (BlockMutationRequest.PLACE.equals(request.action()) && isDoorMaterial(material)) {
            return placeDoor(request, world, material, chunkX, chunkZ);
        }
        if (BlockMutationRequest.PLACE.equals(request.action()) && isBedMaterial(material)) {
            return placeBed(request, world, material, chunkX, chunkZ);
        }

        if (BlockMutationRequest.PLACE.equals(request.action())) {
            BlockData placementData = createPlacementBlockData(material, request, block);
            if (isTwoBlockBisectedPlacement(material, placementData)) {
                return placeTwoHighBisected(request, world, material, placementData, chunkX, chunkZ);
            }
            block.setBlockData(placementData, true);
        }
        chunkDirtyMarker.mark(chunkX, chunkZ);
        List<BlockDelta> states = publishStates("mesh-mutation", block);
        blockEntityDeltaScheduler.schedule(block, "mesh-mutation");
        physicsResyncScheduler.schedule(request.blockX(), request.y(), request.blockZ(), "mesh-mutation-physics-resync");
        return BlockMutationResponse.ok("Paper block mutation accepted by " + config().shardId,
                mutationSnapshot(request, chunkX, chunkZ), states);
    }


    private BlockData createPlacementBlockData(Material material, BlockMutationRequest request, org.bukkit.block.Block targetBlock) {
        BlockData data = Bukkit.createBlockData(material);
        BlockFace clickedFace = blockFaceFromRequest(request.blockFace());
        BlockFace horizontal = horizontalFaceFromYaw(request.playerYaw());

        if (data instanceof Orientable orientable) {
            Axis axis = axisFromFace(clickedFace);
            if (orientable.getAxes().contains(axis)) {
                orientable.setAxis(axis);
            }
        }

        if (data instanceof FaceAttachable attachable) {
            if (clickedFace == BlockFace.DOWN) {
                attachable.setAttachedFace(FaceAttachable.AttachedFace.CEILING);
            } else if (clickedFace == BlockFace.UP) {
                attachable.setAttachedFace(FaceAttachable.AttachedFace.FLOOR);
            } else {
                attachable.setAttachedFace(FaceAttachable.AttachedFace.WALL);
            }
        }

        if (data instanceof Directional directional) {
            BlockFace facing = directionalPlacementFace(material, clickedFace, horizontal);
            setFacingIfAllowed(directional, facing);
        }

        if (data instanceof Rotatable rotatable) {
            setRotationIfAllowed(rotatable, horizontal.getOppositeFace());
        }

        if (data instanceof Hangable hangable) {
            hangable.setHanging(clickedFace == BlockFace.DOWN);
        }

        if (data instanceof Slab slab) {
            if (clickedFace == BlockFace.DOWN || (clickedFace != BlockFace.UP && request.cursorY() > 0.5F)) {
                slab.setType(Slab.Type.TOP);
            } else {
                slab.setType(Slab.Type.BOTTOM);
            }
        }

        if (data instanceof Stairs stairs) {
            stairs.setHalf(clickedFace == BlockFace.DOWN || (clickedFace != BlockFace.UP && request.cursorY() > 0.5F)
                    ? Bisected.Half.TOP
                    : Bisected.Half.BOTTOM);
            stairs.setShape(Stairs.Shape.STRAIGHT);
        }

        if (data instanceof TrapDoor trapDoor) {
            trapDoor.setHalf(clickedFace == BlockFace.DOWN || (clickedFace != BlockFace.UP && request.cursorY() > 0.5F)
                    ? Bisected.Half.TOP
                    : Bisected.Half.BOTTOM);
            trapDoor.setOpen(false);
            trapDoor.setPowered(false);
        }

        if (data instanceof Bisected bisected && !(data instanceof Door) && !(data instanceof Bed) && !(data instanceof Stairs) && !(data instanceof TrapDoor)) {
            bisected.setHalf(Bisected.Half.BOTTOM);
        }

        if (data instanceof Waterlogged waterlogged) {
            waterlogged.setWaterlogged(targetBlock.getType() == Material.WATER);
        }

        return data;
    }

    private static BlockFace blockFaceFromRequest(String raw) {
        if (raw == null || raw.isBlank()) {
            return BlockFace.UP;
        }
        try {
            String name = raw.toUpperCase(Locale.ROOT);
            if (name.equals("TOP")) name = "UP";
            if (name.equals("BOTTOM")) name = "DOWN";
            return BlockFace.valueOf(name);
        } catch (Exception ignored) {
            return BlockFace.UP;
        }
    }

    private static Axis axisFromFace(BlockFace face) {
        return switch (face) {
            case EAST, WEST -> Axis.X;
            case NORTH, SOUTH -> Axis.Z;
            default -> Axis.Y;
        };
    }

    private static BlockFace directionalPlacementFace(Material material, BlockFace clickedFace, BlockFace horizontal) {
        String name = material.name();
        if (name.equals("HOPPER")) {
            BlockFace output = clickedFace.getOppositeFace();
            return output == BlockFace.UP ? BlockFace.DOWN : output;
        }
        if (clickedFace != BlockFace.UP && clickedFace != BlockFace.DOWN) {
            if (name.contains("WALL_")
                    || name.endsWith("_WALL_SIGN")
                    || name.endsWith("_WALL_HANGING_SIGN")
                    || name.endsWith("_WALL_TORCH")
                    || name.endsWith("_WALL_HEAD")
                    || name.endsWith("_WALL_SKULL")
                    || name.equals("LADDER")
                    || name.equals("VINE")) {
                return clickedFace;
            }
            if (name.equals("END_ROD") || name.equals("LIGHTNING_ROD")) {
                return clickedFace;
            }
        }
        if (clickedFace == BlockFace.UP || clickedFace == BlockFace.DOWN) {
            if (name.equals("END_ROD") || name.equals("LIGHTNING_ROD")) {
                return clickedFace;
            }
        }
        // Stairs and fence gates face along the player's view; wall-mounted
        // trapdoors and switches use the clicked support face instead.
        if (name.endsWith("_STAIRS") || name.endsWith("_FENCE_GATE")) return horizontal;
        if (name.endsWith("_TRAPDOOR") || name.endsWith("_BUTTON") || name.equals("LEVER")) {
            if (clickedFace != BlockFace.UP && clickedFace != BlockFace.DOWN) return clickedFace;
            if (!name.endsWith("_TRAPDOOR")) return horizontal;
        }
        // Common player-facing containers/furnaces face back toward the player.
        return horizontal.getOppositeFace();
    }

    private static void setFacingIfAllowed(Directional directional, BlockFace face) {
        if (directional.getFaces().contains(face)) {
            directional.setFacing(face);
            return;
        }
        BlockFace opposite = face.getOppositeFace();
        if (directional.getFaces().contains(opposite)) {
            directional.setFacing(opposite);
        }
    }

    private static void setRotationIfAllowed(Rotatable rotatable, BlockFace face) {
        // Bukkit/Paper Rotatable does not expose getFaces(); unlike Directional, it only
        // provides getRotation()/setRotation(). Try the requested direction, then a
        // sensible opposite/fallback. Some rotatable block data accepts only horizontal
        // faces, while signs may accept more rotations depending on API/version.
        if (trySetRotation(rotatable, face)) {
            return;
        }
        if (trySetRotation(rotatable, face.getOppositeFace())) {
            return;
        }
        if (trySetRotation(rotatable, BlockFace.NORTH)) {
            return;
        }
        trySetRotation(rotatable, rotatable.getRotation());
    }

    private static boolean trySetRotation(Rotatable rotatable, BlockFace face) {
        try {
            rotatable.setRotation(face);
            return true;
        } catch (IllegalArgumentException | UnsupportedOperationException ignored) {
            return false;
        }
    }

    private static boolean isTwoBlockBisectedPlacement(Material material, BlockData data) {
        if (!(data instanceof Bisected)) {
            return false;
        }
        if (data instanceof Door || data instanceof Bed || data instanceof Stairs || data instanceof TrapDoor) {
            return false;
        }
        String name = material.name();
        return name.equals("TALL_GRASS")
                || name.equals("LARGE_FERN")
                || name.equals("SUNFLOWER")
                || name.equals("LILAC")
                || name.equals("ROSE_BUSH")
                || name.equals("PEONY")
                || name.equals("PITCHER_PLANT");
    }

    private BlockMutationResponse placeTwoHighBisected(BlockMutationRequest request, World world, Material material, BlockData lowerData, int chunkX, int chunkZ) {
        if (request.y() + 1 >= world.getMaxHeight()) {
            return BlockMutationResponse.fail("not enough build height for two-block plant");
        }
        org.bukkit.block.Block lowerBlock = world.getBlockAt(request.blockX(), request.y(), request.blockZ());
        org.bukkit.block.Block upperBlock = world.getBlockAt(request.blockX(), request.y() + 1, request.blockZ());
        if (!isReplaceablePaper(upperBlock)) {
            return BlockMutationResponse.fail("not enough vertical space for two-block plant");
        }
        BlockData upperData = Bukkit.createBlockData(material);
        if (lowerData instanceof Bisected lowerBisected && upperData instanceof Bisected upperBisected) {
            lowerBisected.setHalf(Bisected.Half.BOTTOM);
            upperBisected.setHalf(Bisected.Half.TOP);
        }
        lowerBlock.setBlockData(lowerData, false);
        upperBlock.setBlockData(upperData, false);
        chunkDirtyMarker.mark(chunkX, chunkZ);
        chunkDirtyMarker.mark(upperBlock.getChunk().getX(), upperBlock.getChunk().getZ());
        return BlockMutationResponse.ok("Paper two-block placement accepted by " + config().shardId,
                mutationSnapshot(request, chunkX, chunkZ), publishStates("mesh-two-high-place", upperBlock, lowerBlock));
    }

    private BlockMutationResponse placeBed(BlockMutationRequest request, World world, Material material, int chunkX, int chunkZ) {
        BlockFace facing = horizontalFaceFromYaw(request.playerYaw());
        org.bukkit.block.Block footBlock = world.getBlockAt(request.blockX(), request.y(), request.blockZ());
        org.bukkit.block.Block headBlock = footBlock.getRelative(facing);
        if (request.y() < world.getMinHeight() || request.y() >= world.getMaxHeight()) {
            return BlockMutationResponse.fail("bed outside build height");
        }
        if (!config().ownsBlockStrict(headBlock.getX(), headBlock.getZ())) {
            return BlockMutationResponse.fail("bed head would cross shard boundary");
        }
        if (!isReplaceablePaper(footBlock)) {
            return BlockMutationResponse.fail("bed foot target is occupied");
        }
        if (!isReplaceablePaper(headBlock)) {
            return BlockMutationResponse.fail("not enough horizontal space for bed");
        }
        BlockData footData = Bukkit.createBlockData(material);
        BlockData headData = Bukkit.createBlockData(material);
        if (footData instanceof Bed footBed && headData instanceof Bed headBed) {
            footBed.setPart(Bed.Part.FOOT);
            footBed.setFacing(facing);
            headBed.setPart(Bed.Part.HEAD);
            headBed.setFacing(facing);
        } else {
            return BlockMutationResponse.fail("Paper did not create bed block data for " + material.key().asString());
        }
        footBlock.setBlockData(footData, false);
        headBlock.setBlockData(headData, false);
        chunkDirtyMarker.mark(footBlock.getChunk().getX(), footBlock.getChunk().getZ());
        chunkDirtyMarker.mark(headBlock.getChunk().getX(), headBlock.getChunk().getZ());
        return BlockMutationResponse.ok("Paper bed placement accepted by " + config().shardId,
                mutationSnapshot(request, chunkX, chunkZ), publishStates("mesh-bed-place", headBlock, footBlock));
    }

    /** Return the same versioned states that are published to the live stream. */
    private List<BlockDelta> publishStates(String reason, org.bukkit.block.Block... blocks) {
        List<BlockDelta> states = new ArrayList<>(blocks.length);
        for (org.bukkit.block.Block block : blocks) {
            if (block == null || !config().ownsBlockStrict(block.getX(), block.getZ())) continue;
            chunkDirtyMarker.mark(block.getChunk().getX(), block.getChunk().getZ());
            BlockDelta delta = blockDeltaPublisher.publish(
                    block.getX(), block.getY(), block.getZ(), blockDataKey(block), reason);
            if (delta != null) states.add(delta);
        }
        return states;
    }

    private BlockMutationResponse breakBlock(BlockMutationRequest request, World world,
                                             org.bukkit.block.Block block, int chunkX, int chunkZ) {
        Material original = block.getType();
        if (original.isAir()) return BlockMutationResponse.fail("block already broken");
        if (block.getBlockData() instanceof Bed bed) {
            BlockFace face = bed.getPart() == Bed.Part.FOOT ? bed.getFacing() : bed.getFacing().getOppositeFace();
            if (!config().ownsBlockStrict(block.getX() + face.getModX(), block.getZ() + face.getModZ())) {
                return BlockMutationResponse.fail("bed would cross shard authority boundary");
            }
        }
        org.bukkit.block.Block paired = pairedBreakBlock(block);

        if (request.paperInventoryAuthority()) {
            // Only the controlling, local CraftPlayer may run the native break path.
            // A standby must never consume tools or decide loot on another shard.
            org.bukkit.entity.Player player = Bukkit.getPlayer(request.playerId());
            if (!controllingBackendPlayer.test(request.playerId()) || player == null
                    || !player.isOnline() || player.getWorld() != world) {
                return BlockMutationResponse.fail("active Paper player unavailable for native break");
            }
            org.bukkit.GameMode mode = player.getGameMode();
            if (!BlockBreakRules.nativeModeMatches(mode, request.dropItems())) {
                return BlockMutationResponse.fail("Paper game mode disagrees with break request");
            }
            // Native player destruction invokes the actual block's playerWillDestroy /
            // playerDestroy hooks and loot rules (including paired blocks, containers,
            // tool enchantments, durability and cancellable BlockBreakEvent).
            if (!player.breakBlock(block)) {
                return BlockMutationResponse.fail("native Paper block break rejected");
            }
        } else if (paired != null) {
            // Legacy/remote requests have no local inventory authority. Resolve loot
            // once from the canonical half BEFORE either half can disappear via physics.
            org.bukkit.block.Block loot = lootHalf(block, paired);
            org.bukkit.block.Block secondary = loot == block ? paired : block;
            boolean removed = BlockBreakRules.removePair(request.dropItems() && tileDrops(world),
                    () -> new ArrayList<>(loot.getDrops()),
                    () -> removeStructureHalf(secondary, false),
                    () -> secondary.getType() != original,
                    () -> removeStructureHalf(loot, true),
                    () -> loot.getType() != original && secondary.getType() != original,
                    drop -> {
                        if (drop != null && !drop.getType().isAir() && drop.getAmount() > 0) {
                            world.dropItemNaturally(loot.getLocation().add(.5, .5, .5), drop);
                        }
                    });
            if (!removed) return BlockMutationResponse.fail("paired block removal incomplete");
        } else if (request.dropItems()) {
            boolean broken = block.breakNaturally();
            if (!broken && !block.getType().isAir()) block.setType(Material.AIR, true);
        } else {
            // Ordinary containers release their contents via Paper block removal.
            // A filled shulker is the exception: keep its inventory inside the item.
            List<ItemStack> packed = tileDrops(world) && block.getState() instanceof ShulkerBox box
                    && hasContents(box.getInventory().getContents()) ? new ArrayList<>(block.getDrops()) : List.of();
            block.setType(Material.AIR, true);
            if (block.getType() == original) return BlockMutationResponse.fail("creative block removal failed");
            for (ItemStack drop : packed) {
                if (drop != null && !drop.getType().isAir() && drop.getAmount() > 0) {
                    world.dropItemNaturally(block.getLocation().add(.5, .5, .5), drop);
                }
            }
        }
        List<BlockDelta> states = publishStates("mesh-mutation-break", block, paired);
        finishBreakCoordinate(block, original);
        if (paired != null) finishBreakCoordinate(paired, original);
        return BlockMutationResponse.ok("Paper block break accepted by " + config().shardId,
                mutationSnapshot(request, chunkX, chunkZ), states);
    }

    private static boolean tileDrops(World world) {
        return Boolean.TRUE.equals(world.getGameRuleValue(GameRule.DO_TILE_DROPS));
    }

    private static boolean hasContents(ItemStack[] contents) {
        for (ItemStack item : contents) {
            if (item != null && !item.getType().isAir() && item.getAmount() > 0) return true;
        }
        return false;
    }

    private static org.bukkit.block.Block lootHalf(org.bukkit.block.Block clicked, org.bukkit.block.Block paired) {
        BlockData data = clicked.getBlockData();
        if (data instanceof Bed bed) return BlockBreakRules.clickedLootHalf(bed.getPart()) ? clicked : paired;
        if (data instanceof Bisected bisected) return BlockBreakRules.clickedLootHalf(bisected.getHalf()) ? clicked : paired;
        return clicked;
    }

    private static void removeStructureHalf(org.bukkit.block.Block block, boolean physics) {
        BlockData data = block.getBlockData();
        boolean water = (data instanceof Waterlogged waterlogged && waterlogged.isWaterlogged())
                || block.getType() == Material.TALL_SEAGRASS;
        block.setType(water ? Material.WATER : Material.AIR, physics);
    }

    private void finishBreakCoordinate(org.bukkit.block.Block block, Material original) {
        int x = block.getX(), y = block.getY(), z = block.getZ();
        if (block.getType() != original) {
            blockEntityRevisionRemover.remove(x, y, z);
            blockEntityDeltaPublisher.publish(BlockEntityDelta.remove(config().shardId, config().dimension,
                    blockEntityDeltaSequence.getAsLong(), x, y, z, "mesh-mutation-break"));
            if (!block.getType().isAir()) blockEntityDeltaScheduler.schedule(block, "mesh-break-replacement");
        }
        physicsResyncScheduler.schedule(x, y, z, "mesh-mutation-break-physics-resync");
        nearbyItemDeltaScheduler.schedule(x, y, z, "mesh-mutation-break-drops");
    }

    /** Capture a multi-block structure's other coordinate before breaking it. */
    private org.bukkit.block.Block pairedBreakBlock(org.bukkit.block.Block block) {
        BlockData data = block.getBlockData();
        org.bukkit.block.Block other;
        if (data instanceof Bed bed) {
            BlockFace face = bed.getPart() == Bed.Part.FOOT ? bed.getFacing() : bed.getFacing().getOppositeFace();
            other = block.getRelative(face);
            if (!(other.getBlockData() instanceof Bed otherBed)
                    || otherBed.getPart() == bed.getPart() || otherBed.getFacing() != bed.getFacing()) return null;
        } else if (data instanceof Bisected bisected
                && (data instanceof Door || isTwoBlockBisectedPlacement(block.getType(), data)
                    || block.getType() == Material.SMALL_DRIPLEAF || block.getType() == Material.TALL_SEAGRASS)) {
            int dy = bisected.getHalf() == Bisected.Half.TOP ? -1 : 1;
            if (block.getY() + dy < block.getWorld().getMinHeight()
                    || block.getY() + dy >= block.getWorld().getMaxHeight()) return null;
            other = block.getRelative(0, dy, 0);
            if (!(other.getBlockData() instanceof Bisected otherHalf)
                    || otherHalf.getHalf() == bisected.getHalf()) return null;
        } else {
            return null;
        }
        return other.getType() == block.getType() && config().ownsBlockStrict(other.getX(), other.getZ())
                ? other : null;
    }

    private static boolean isReplaceablePaper(org.bukkit.block.Block block) {
        Material material = block.getType();
        return material.isAir()
                || material == Material.WATER
                || material == Material.LAVA
                || (block.isPassable() && !material.isSolid());
    }


    private BlockMutationResponse placeDoor(BlockMutationRequest request, World world, Material material, int chunkX, int chunkZ) {
        if (request.y() + 1 >= world.getMaxHeight()) {
            return BlockMutationResponse.fail("not enough build height for door");
        }
        org.bukkit.block.Block lowerBlock = world.getBlockAt(request.blockX(), request.y(), request.blockZ());
        org.bukkit.block.Block upperBlock = world.getBlockAt(request.blockX(), request.y() + 1, request.blockZ());
        if (!isReplaceablePaper(upperBlock)) {
            return BlockMutationResponse.fail("not enough vertical space for door");
        }

        BlockFace facing = horizontalFaceFromYaw(request.playerYaw());
        Door.Hinge hinge = doorPlacementHinge(lowerBlock, facing, request);
        boolean powered = lowerBlock.isBlockPowered() || lowerBlock.isBlockIndirectlyPowered()
                || upperBlock.isBlockPowered() || upperBlock.isBlockIndirectlyPowered();
        lowerBlock.setType(material, false);
        upperBlock.setType(material, false);

        BlockData lowerData = lowerBlock.getBlockData();
        BlockData upperData = upperBlock.getBlockData();
        if (lowerData instanceof Door lowerDoor && upperData instanceof Door upperDoor) {
            lowerDoor.setHalf(Bisected.Half.BOTTOM);
            lowerDoor.setFacing(facing);
            lowerDoor.setHinge(hinge);
            lowerDoor.setOpen(powered);
            lowerDoor.setPowered(powered);
            upperDoor.setHalf(Bisected.Half.TOP);
            upperDoor.setFacing(facing);
            upperDoor.setOpen(powered);
            upperDoor.setPowered(powered);
            upperDoor.setHinge(hinge);
            // Apply both halves without physics. Applying physics while one half is mid-update can
            // briefly invalidate the door and the gateway may receive a stale AIR delta for the
            // lower half, especially for non-north facings.
            lowerBlock.setBlockData(lowerDoor, false);
            upperBlock.setBlockData(upperDoor, false);
        } else {
            // Defensive rollback if Bukkit returned unexpected data for a door material.
            lowerBlock.setType(Material.AIR, false);
            upperBlock.setType(Material.AIR, false);
            return BlockMutationResponse.fail("Paper did not create door block data for " + material.key().asString());
        }

        chunkDirtyMarker.mark(chunkX, chunkZ);
        chunkDirtyMarker.mark(upperBlock.getChunk().getX(), upperBlock.getChunk().getZ());
        // Send upper first and lower second. The client can render a lower-only door briefly, but a
        // top-only door looks broken. Sending the lower half last also wins over any stale local
        // predicted lower-state from the gateway client.
        return BlockMutationResponse.ok("Paper door placement accepted by " + config().shardId,
                mutationSnapshot(request, chunkX, chunkZ), publishStates("mesh-door-place", upperBlock, lowerBlock));
    }

    private Door.Hinge doorPlacementHinge(org.bukkit.block.Block lower, BlockFace facing, BlockMutationRequest request) {
        BlockFace left = switch (facing) {
            case NORTH -> BlockFace.WEST;
            case EAST -> BlockFace.NORTH;
            case SOUTH -> BlockFace.EAST;
            case WEST -> BlockFace.SOUTH;
            default -> BlockFace.WEST;
        };
        org.bukkit.block.Block leftLower = lower.getRelative(left);
        org.bukkit.block.Block rightLower = lower.getRelative(left.getOppositeFace());
        boolean leftDoor = leftLower.getBlockData() instanceof Door door && door.getHalf() == Bisected.Half.BOTTOM;
        boolean rightDoor = rightLower.getBlockData() instanceof Door door && door.getHalf() == Bisected.Half.BOTTOM;
        int leftSolid = (leftLower.getType().isOccluding() ? 1 : 0)
                + (leftLower.getRelative(BlockFace.UP).getType().isOccluding() ? 1 : 0);
        int rightSolid = (rightLower.getType().isOccluding() ? 1 : 0)
                + (rightLower.getRelative(BlockFace.UP).getType().isOccluding() ? 1 : 0);
        return PlacementHinge.right(facing.getModX(), facing.getModZ(), leftSolid, rightSolid,
                leftDoor, rightDoor, request.cursorX(), request.cursorZ()) ? Door.Hinge.RIGHT : Door.Hinge.LEFT;
    }

    private static boolean isDoorMaterial(Material material) {
        return material != null && material.name().endsWith("_DOOR");
    }

    private static boolean isBedMaterial(Material material) {
        return material != null && material.name().endsWith("_BED");
    }

    private static BlockFace horizontalFaceFromYaw(float yaw) {
        float normalized = yaw % 360.0F;
        if (normalized < 0.0F) normalized += 360.0F;
        if (normalized >= 45.0F && normalized < 135.0F) return BlockFace.WEST;
        if (normalized >= 135.0F && normalized < 225.0F) return BlockFace.NORTH;
        if (normalized >= 225.0F && normalized < 315.0F) return BlockFace.EAST;
        return BlockFace.SOUTH;
    }

    private BlockMutationResponse interactBlock(BlockMutationRequest request, World world, int chunkX, int chunkZ) {
        org.bukkit.block.Block block = world.getBlockAt(request.blockX(), request.y(), request.blockZ());
        BlockData data = block.getBlockData();

        org.bukkit.block.Block canonicalBlock = canonicalInteractionBlock(block, data);
        if (isDuplicateBlockInteraction(request, canonicalBlock)) {
            org.bukkit.block.Block paired = canonicalBlock.getBlockData() instanceof Door
                    ? pairedBreakBlock(canonicalBlock) : null;
            return BlockMutationResponse.ok("duplicate block interaction suppressed by " + config().shardId,
                    mutationSnapshot(request, chunkX, chunkZ), publishStates("mesh-interact-duplicate", canonicalBlock, paired));
        }

        if (canonicalBlock != block) {
            block = canonicalBlock;
            data = block.getBlockData();
        }

        if (data instanceof Door) {
            return interactDoor(request, world, block, chunkX, chunkZ);
        }

        boolean handled = false;

        if (data instanceof Gate gate) {
            // Vanilla changes the facing only when opening a closed gate
            // from the opposite direction. Closing preserves the last facing.
            gate.setFacing(FenceGateInteraction.facingAfterUse(gate.getFacing(),
                    horizontalFaceFromYaw(request.playerYaw()), gate.isOpen()));
            gate.setOpen(!gate.isOpen());
            block.setBlockData(gate, false);
            handled = true;
        } else if (data instanceof Openable openable) {
            openable.setOpen(!openable.isOpen());
            // Avoid applying physics on simple open/close operations; the adapter publishes the
            // exact final block-data deltas itself. This prevents visible close/open flicker from
            // transient neighbor updates.
            block.setBlockData(openable, false);
            handled = true;
        } else if (data instanceof Powerable powerable) {
            boolean button = block.getType().name().endsWith("_BUTTON");
            if (button && powerable.isPowered()) {
                // Vanilla ignores additional presses until the current button releases.
                return BlockMutationResponse.ok("Paper button already powered", mutationSnapshot(request, chunkX, chunkZ),
                        publishStates("mesh-button-already-powered", block));
            }
            powerable.setPowered(!powerable.isPowered());
            block.setBlockData(powerable, false);
            handled = true;

            if (button && powerable.isPowered()) {
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    try {
                        org.bukkit.block.Block current = world.getBlockAt(request.blockX(), request.y(), request.blockZ());
                        BlockData currentData = current.getBlockData();
                        if (currentData instanceof Powerable currentPowerable && currentPowerable.isPowered()) {
                            currentPowerable.setPowered(false);
                            current.setBlockData(currentPowerable, false);
                            chunkDirtyMarker.mark(chunkX, chunkZ);
                            blockDeltaPublisher.publish(request.blockX(), request.y(), request.blockZ(), blockDataKey(current), "mesh-button-release");
                            physicsResyncScheduler.schedule(request.blockX(), request.y(), request.blockZ(), "mesh-button-release-physics-resync");
                        }
                    } catch (Exception e) {
                        plugin.getLogger().warning("button release failed at " + request.blockX() + "," + request.y() + "," + request.blockZ() + ": " + e.getMessage());
                    }
                }, block.getType().name().equals("STONE_BUTTON") || block.getType().name().equals("POLISHED_BLACKSTONE_BUTTON") ? 20L : 30L);
            }
        }

        if (!handled) {
            return BlockMutationResponse.fail("block is not a simple interactable: " + block.getType().key().asString());
        }

        chunkDirtyMarker.mark(chunkX, chunkZ);
        return BlockMutationResponse.ok("Paper block interaction accepted by " + config().shardId,
                mutationSnapshot(request, chunkX, chunkZ), publishStates("mesh-block-interact", block));
    }



    private org.bukkit.block.Block canonicalInteractionBlock(org.bukkit.block.Block block, BlockData data) {
        if (data instanceof Door door && door.getHalf() == Bisected.Half.TOP) {
            return block.getRelative(0, -1, 0);
        }
        return block;
    }

    private BlockMutationResponse interactDoor(BlockMutationRequest request, World world, org.bukkit.block.Block lowerBlock, int chunkX, int chunkZ) {
        BlockData lowerData = lowerBlock.getBlockData();
        if (!(lowerData instanceof Door lowerDoor)) {
            return BlockMutationResponse.fail("canonical door block was not a door");
        }
        if (lowerDoor.getHalf() == Bisected.Half.TOP) {
            lowerBlock = lowerBlock.getRelative(0, -1, 0);
            lowerData = lowerBlock.getBlockData();
            if (!(lowerData instanceof Door correctedLowerDoor)) {
                return BlockMutationResponse.fail("lower door half missing");
            }
            lowerDoor = correctedLowerDoor;
        }

        org.bukkit.block.Block upperBlock = lowerBlock.getRelative(0, 1, 0);
        BlockData upperData = upperBlock.getBlockData();
        if (!(upperData instanceof Door upperDoor)) {
            return BlockMutationResponse.fail("upper door half missing");
        }

        boolean open = !lowerDoor.isOpen();

        lowerDoor.setHalf(Bisected.Half.BOTTOM);
        lowerDoor.setOpen(open);

        upperDoor.setHalf(Bisected.Half.TOP);
        upperDoor.setFacing(lowerDoor.getFacing());
        upperDoor.setHinge(lowerDoor.getHinge());
        upperDoor.setOpen(open);
        upperDoor.setPowered(lowerDoor.isPowered());

        // Apply the paired door state without physics, then publish both halves as one semantic
        // door change. Updating only the clicked half was the root cause of split doors.
        upperBlock.setBlockData(upperDoor, false);
        lowerBlock.setBlockData(lowerDoor, false);

        chunkDirtyMarker.mark(lowerBlock.getChunk().getX(), lowerBlock.getChunk().getZ());
        chunkDirtyMarker.mark(upperBlock.getChunk().getX(), upperBlock.getChunk().getZ());
        BlockDelta authoritativeUpper = blockDeltaPublisher.publish(
                upperBlock.getX(), upperBlock.getY(), upperBlock.getZ(),
                blockDataKey(upperBlock), "mesh-door-interact-paired-upper");
        BlockDelta authoritativeLower = blockDeltaPublisher.publish(
                lowerBlock.getX(), lowerBlock.getY(), lowerBlock.getZ(),
                blockDataKey(lowerBlock), "mesh-door-interact-paired-lower");

        // Return both final states IN THE SAME RPC reply that acknowledges the
        // interaction. Gateway must not acknowledge the client's prediction
        // until these Paper-authored halves have been reconciled atomically.
        java.util.List<BlockDelta> states = new java.util.ArrayList<>(2);
        if (authoritativeUpper != null) states.add(authoritativeUpper);
        if (authoritativeLower != null) states.add(authoritativeLower);
        return BlockMutationResponse.ok("Paper door interaction accepted by " + config().shardId,
                mutationSnapshot(request, chunkX, chunkZ), states);
    }

    private boolean isDuplicateBlockInteraction(BlockMutationRequest request, org.bukkit.block.Block block) {
        long now = System.currentTimeMillis();
        if (!request.includeSnapshot()) {
            // Local Gateway packets are sequence-tracked and main-hand filtered.
            // Suppress only an actual replay of the same mesh request, not a new click.
            recentLocalInteractions.entrySet().removeIf(entry -> now - entry.getValue() > 5_000L);
            InteractionIdentity identity = new InteractionIdentity(request.playerId(), request.sequence(),
                    block.getX(), block.getY(), block.getZ());
            return recentLocalInteractions.putIfAbsent(identity, now) != null;
        }
        // Preserve the legacy portal interaction policy until portal prediction is reconciled.
        String key = request.playerId() + ":" + request.action() + ":" + block.getWorld().getUID() + ":" + block.getX() + ":" + block.getY() + ":" + block.getZ();
        Long previous = recentBlockInteractions.put(key, now);
        recentBlockInteractions.entrySet().removeIf(entry -> now - entry.getValue() > BLOCK_INTERACTION_DEDUP_MILLIS * 4L);
        return previous != null && now - previous <= BLOCK_INTERACTION_DEDUP_MILLIS;
    }

    private void publishDoorOtherHalfIfNeeded(org.bukkit.block.Block block, String reason) {
        BlockData data = block.getBlockData();
        if (!(data instanceof Door door)) {
            return;
        }
        org.bukkit.block.Block other = door.getHalf() == Bisected.Half.BOTTOM
                ? block.getRelative(0, 1, 0)
                : block.getRelative(0, -1, 0);
        if (!config().ownsBlockStrict(other.getX(), other.getZ())) {
            return;
        }
        chunkDirtyMarker.mark(other.getChunk().getX(), other.getChunk().getZ());
        blockDeltaPublisher.publish(other.getX(), other.getY(), other.getZ(), blockDataKey(other), reason);
    }

    private static String blockDataKey(org.bukkit.block.Block block) {
        return block.getBlockData().getAsString(false);
    }


}
