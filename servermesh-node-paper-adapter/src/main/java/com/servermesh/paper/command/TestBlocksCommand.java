package com.servermesh.paper.command;

import com.servermesh.common.blockentity.BlockEntityDelta;
import com.servermesh.common.blockentity.BlockEntitySnapshot;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.common.world.PortalCoordinateMapper;
import com.servermesh.paper.config.PaperNodeConfig;

import org.bukkit.Axis;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Beacon;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Container;
import org.bukkit.block.Sign;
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
import org.bukkit.block.data.type.Switch;
import org.bukkit.block.data.type.TrapDoor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.function.LongSupplier;

/**
 * Handles the /servermeshpaper testblocks harness separate from the core adapter plugin.
 */
public final class TestBlocksCommand {
    private final JavaPlugin plugin;
    private final Supplier<PaperNodeConfig> configSupplier;
    private final WorldSupplier worldSupplier;
    private final Consumer<String> clearChunkCache;
    private final BlockDeltaPublisher blockDeltaPublisher;
    private final BlockEntityDeltaPublisher blockEntityDeltaPublisher;
    private final ChunkDirtyMarker chunkDirtyMarker;
    private final BlockEntityRevisionBumper blockEntityRevisionBumper;
    private final BlockEntitySnapshotProvider blockEntitySnapshotProvider;
    private final LongSupplier blockEntityDeltaSequence;

    public TestBlocksCommand(JavaPlugin plugin,
                             Supplier<PaperNodeConfig> configSupplier,
                             WorldSupplier worldSupplier,
                             Consumer<String> clearChunkCache,
                             BlockDeltaPublisher blockDeltaPublisher,
                             BlockEntityDeltaPublisher blockEntityDeltaPublisher,
                             ChunkDirtyMarker chunkDirtyMarker,
                             BlockEntityRevisionBumper blockEntityRevisionBumper,
                             BlockEntitySnapshotProvider blockEntitySnapshotProvider,
                             LongSupplier blockEntityDeltaSequence) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.worldSupplier = Objects.requireNonNull(worldSupplier, "worldSupplier");
        this.clearChunkCache = Objects.requireNonNull(clearChunkCache, "clearChunkCache");
        this.blockDeltaPublisher = Objects.requireNonNull(blockDeltaPublisher, "blockDeltaPublisher");
        this.blockEntityDeltaPublisher = Objects.requireNonNull(blockEntityDeltaPublisher, "blockEntityDeltaPublisher");
        this.chunkDirtyMarker = Objects.requireNonNull(chunkDirtyMarker, "chunkDirtyMarker");
        this.blockEntityRevisionBumper = Objects.requireNonNull(blockEntityRevisionBumper, "blockEntityRevisionBumper");
        this.blockEntitySnapshotProvider = Objects.requireNonNull(blockEntitySnapshotProvider, "blockEntitySnapshotProvider");
        this.blockEntityDeltaSequence = Objects.requireNonNull(blockEntityDeltaSequence, "blockEntityDeltaSequence");
    }

    public interface WorldSupplier {
        World get();
    }

    public interface BlockDeltaPublisher {
        void publish(int blockX, int y, int blockZ, String materialKey, String reason);
    }

    public interface BlockEntityDeltaPublisher {
        void publish(BlockEntityDelta delta);
    }

    public interface ChunkDirtyMarker {
        void mark(int chunkX, int chunkZ);
    }

    public interface BlockEntityRevisionBumper {
        void bump(org.bukkit.block.Block block);
    }

    public interface BlockEntitySnapshotProvider {
        BlockEntitySnapshot snapshot(org.bukkit.block.Block block);
    }

    private PaperNodeConfig config() {
        return configSupplier.get();
    }

    private World world() {
        return worldSupplier.get();
    }

    private static String blockDataKey(org.bukkit.block.Block block) {
        return block.getBlockData().getAsString(true);
    }

    public boolean handle(CommandSender sender, String[] args) {
        World world;
        try {
            world = world();
        } catch (Exception e) {
            sender.sendMessage("ServerMesh testblocks failed: " + e.getMessage());
            return true;
        }

        boolean clearOnly = args.length > 1 && args[1].equalsIgnoreCase("clear");
        int argOffset = clearOnly ? 2 : 1;
        TestBlockOrigin origin = resolveTestBlockOrigin(sender, args, argOffset, world);
        if (origin == null) {
            sender.sendMessage("Usage: /servermeshpaper testblocks [x y z] or /servermeshpaper testblocks clear [x y z]");
            return true;
        }

        Bukkit.getScheduler().runTask(plugin, () -> {
            if (clearOnly) {
                clearTestBlockArea(world, origin.x(), origin.y(), origin.z());
                sender.sendMessage("ServerMesh block-state/GUI test area cleared at " + origin.x() + " " + origin.y() + " " + origin.z());
                return;
            }
            clearTestBlockArea(world, origin.x(), origin.y(), origin.z());
            int placed = buildBlockStateTestPlatform(world, origin.x(), origin.y(), origin.z());
            clearChunkCache.accept("testblocks generated");
            sender.sendMessage("ServerMesh block-state + GUI test platform generated at " + origin.x() + " " + origin.y() + " " + origin.z()
                    + " (" + placed + " test blocks). View it through the gateway, open each GUI block, then restart Paper/gateway and revisit it.");
        });
        return true;
    }

    public boolean handlePortal(CommandSender sender, String[] args) {
        World world;
        try {
            world = world();
        } catch (Exception e) {
            sender.sendMessage("ServerMesh testportal failed: " + e.getMessage());
            return true;
        }

        boolean clearOnly = args.length > 1 && args[1].equalsIgnoreCase("clear");
        int modeOffset = clearOnly ? 2 : 1;
        boolean pairedMode = args.length > modeOffset && isPairedPortalMode(args[modeOffset]);
        int coordinateOffset = pairedMode ? modeOffset + 1 : modeOffset;

        if (pairedMode && args.length < coordinateOffset + 3) {
            sender.sendMessage("Usage: /servermeshpaper testportal [clear] pair <overworldX> <y> <overworldZ> [axis=x|z]");
            sender.sendMessage("Pair mode uses canonical Overworld coordinates and maps X/Z by 8:1 on Nether Paper servers.");
            return true;
        }

        TestBlockOrigin requestedOrigin = pairedMode
                ? resolveExplicitPortalOrigin(args, coordinateOffset, world)
                : resolveTestBlockOrigin(sender, args, coordinateOffset, world);
        if (requestedOrigin == null) {
            sender.sendMessage("Usage: /servermeshpaper testportal [x y z] [axis=x|z]");
            sender.sendMessage("   or: /servermeshpaper testportal [clear] pair <overworldX> <y> <overworldZ> [axis=x|z]");
            return true;
        }
        TestBlockOrigin origin = pairedMode ? mapPairedPortalOrigin(requestedOrigin, world) : requestedOrigin;
        if (origin == null) {
            sender.sendMessage("ServerMesh paired testportal mode only supports minecraft:overworld and minecraft:the_nether.");
            return true;
        }
        Axis axis = resolvePortalAxis(args, coordinateOffset);
        TestBlockOrigin canonicalOrigin = pairedMode ? requestedOrigin : canonicalOverworldOrigin(origin, world);
        TestBlockOrigin counterpartOrigin = counterpartPortalOrigin(origin, world);

        Bukkit.getScheduler().runTask(plugin, () -> {
            clearPortalTestArea(world, origin.x(), origin.y(), origin.z(), axis);
            if (clearOnly) {
                clearChunkCache.accept("testportal cleared");
                sender.sendMessage("ServerMesh test portal cleared at local " + formatOrigin(origin)
                        + " axis=" + axis.name().toLowerCase() + " dimension=" + config().dimension);
                sendPortalPairGuidance(sender, pairedMode, canonicalOrigin, counterpartOrigin, axis);
                sendPortalBoundsWarning(sender, origin);
                return;
            }
            int placed = buildPortalTestScene(world, origin.x(), origin.y(), origin.z(), axis);
            clearChunkCache.accept("testportal generated");
            sender.sendMessage("ServerMesh premade portal test scene generated at local " + formatOrigin(origin)
                    + " axis=" + axis.name().toLowerCase() + " dimension=" + config().dimension + " (" + placed + " blocks).");
            sendPortalPairGuidance(sender, pairedMode, canonicalOrigin, counterpartOrigin, axis);
            sendPortalBoundsWarning(sender, origin);
        });
        return true;
    }

    private static boolean isPairedPortalMode(String value) {
        return value != null && (value.equalsIgnoreCase("pair") || value.equalsIgnoreCase("paired"));
    }

    /**
     * Pair mode treats the entered X/Z as canonical Overworld coordinates. Running the exact same
     * command on both Paper dimensions therefore creates a reversible 8:1 portal pair instead of
     * two unrelated portals at identical local coordinates.
     */
    private TestBlockOrigin resolveExplicitPortalOrigin(String[] args, int coordinateOffset, World world) {
        if (args.length < coordinateOffset + 3) {
            return null;
        }
        try {
            int x = Integer.parseInt(args[coordinateOffset]);
            int y = Integer.parseInt(args[coordinateOffset + 1]);
            int z = Integer.parseInt(args[coordinateOffset + 2]);
            return new TestBlockOrigin(x, clampBuildY(world, y), z);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private TestBlockOrigin mapPairedPortalOrigin(TestBlockOrigin canonicalOverworldOrigin, World world) {
        String dimension = MeshDimension.normalize(config().dimension);
        if (MeshDimension.OVERWORLD.equals(dimension)) {
            return new TestBlockOrigin(
                    clampTestX(canonicalOverworldOrigin.x()),
                    clampBuildY(world, canonicalOverworldOrigin.y()),
                    clampTestZ(canonicalOverworldOrigin.z()));
        }
        if (MeshDimension.NETHER.equals(dimension)) {
            int localX = PortalCoordinateMapper.mapBlockX(MeshDimension.OVERWORLD, MeshDimension.NETHER, canonicalOverworldOrigin.x());
            int localZ = PortalCoordinateMapper.mapBlockZ(MeshDimension.OVERWORLD, MeshDimension.NETHER, canonicalOverworldOrigin.z());
            return new TestBlockOrigin(clampTestX(localX), clampBuildY(world, canonicalOverworldOrigin.y()), clampTestZ(localZ));
        }
        return null;
    }

    private TestBlockOrigin canonicalOverworldOrigin(TestBlockOrigin localOrigin, World world) {
        String dimension = MeshDimension.normalize(config().dimension);
        if (MeshDimension.NETHER.equals(dimension)) {
            return new TestBlockOrigin(
                    PortalCoordinateMapper.mapBlockX(MeshDimension.NETHER, MeshDimension.OVERWORLD, localOrigin.x()),
                    clampBuildY(world, localOrigin.y()),
                    PortalCoordinateMapper.mapBlockZ(MeshDimension.NETHER, MeshDimension.OVERWORLD, localOrigin.z()));
        }
        return localOrigin;
    }

    private TestBlockOrigin counterpartPortalOrigin(TestBlockOrigin localOrigin, World world) {
        String dimension = MeshDimension.normalize(config().dimension);
        if (MeshDimension.OVERWORLD.equals(dimension)) {
            return new TestBlockOrigin(
                    PortalCoordinateMapper.mapBlockX(MeshDimension.OVERWORLD, MeshDimension.NETHER, localOrigin.x()),
                    clampBuildY(world, localOrigin.y()),
                    PortalCoordinateMapper.mapBlockZ(MeshDimension.OVERWORLD, MeshDimension.NETHER, localOrigin.z()));
        }
        if (MeshDimension.NETHER.equals(dimension)) {
            return new TestBlockOrigin(
                    PortalCoordinateMapper.mapBlockX(MeshDimension.NETHER, MeshDimension.OVERWORLD, localOrigin.x()),
                    clampBuildY(world, localOrigin.y()),
                    PortalCoordinateMapper.mapBlockZ(MeshDimension.NETHER, MeshDimension.OVERWORLD, localOrigin.z()));
        }
        return null;
    }

    private void sendPortalPairGuidance(CommandSender sender,
                                        boolean pairedMode,
                                        TestBlockOrigin canonicalOrigin,
                                        TestBlockOrigin counterpartOrigin,
                                        Axis axis) {
        String dimension = MeshDimension.normalize(config().dimension);
        String axisArg = "axis=" + axis.name().toLowerCase(java.util.Locale.ROOT);
        if (pairedMode && canonicalOrigin != null) {
            sender.sendMessage("Paired canonical Overworld origin: " + formatOrigin(canonicalOrigin));
            sender.sendMessage("Run this exact command on the other Paper dimension: /servermeshpaper testportal pair "
                    + canonicalOrigin.x() + " " + canonicalOrigin.y() + " " + canonicalOrigin.z() + " " + axisArg);
            return;
        }
        if (counterpartOrigin == null) {
            return;
        }
        String counterpartDimension = MeshDimension.OVERWORLD.equals(dimension) ? MeshDimension.NETHER : MeshDimension.OVERWORLD;
        sender.sendMessage("Matching " + counterpartDimension + " local portal origin would be " + formatOrigin(counterpartOrigin) + ".");
        TestBlockOrigin canonical = canonicalOrigin;
        if (canonical != null) {
            sender.sendMessage("For repeatable linked tests, run on both dimensions: /servermeshpaper testportal pair "
                    + canonical.x() + " " + canonical.y() + " " + canonical.z() + " " + axisArg);
        }
    }


    private void sendPortalBoundsWarning(CommandSender sender, TestBlockOrigin origin) {
        int centerChunkX = Math.floorDiv(origin.x(), 16);
        int centerChunkZ = Math.floorDiv(origin.z(), 16);
        int radius = 8;
        for (int chunkX = centerChunkX - radius; chunkX <= centerChunkX + radius; chunkX++) {
            for (int chunkZ = centerChunkZ - radius; chunkZ <= centerChunkZ + radius; chunkZ++) {
                if (!config().ownsChunkWithOverlap(chunkX, chunkZ)) {
                    sender.sendMessage("WARNING: Paper adapter bounds do not cover the normal 8-chunk stream area around this portal.");
                    sender.sendMessage("A request such as chunk " + chunkX + "," + chunkZ + " will be rejected. Configured bounds=" + config().bounds);
                    sender.sendMessage("For a full-dimension Nether test shard, use minX/minZ=-30000000 and maxX/maxZ=30000000, then reload/restart Paper.");
                    return;
                }
            }
        }
    }

    private static String formatOrigin(TestBlockOrigin origin) {
        return origin.x() + " " + origin.y() + " " + origin.z();
    }


    private Axis resolvePortalAxis(String[] args, int argOffset) {
        for (int i = argOffset; i < args.length; i++) {
            String value = args[i].trim().toLowerCase(java.util.Locale.ROOT);
            if (value.equals("x") || value.equals("axis=x")) {
                return Axis.X;
            }
            if (value.equals("z") || value.equals("axis=z")) {
                return Axis.Z;
            }
        }
        return Axis.X;
    }

    private void clearPortalTestArea(World world, int baseX, int baseY, int baseZ, Axis axis) {
        for (int dx = -7; dx <= 10; dx++) {
            for (int dz = -7; dz <= 10; dz++) {
                for (int dy = -1; dy <= 7; dy++) {
                    org.bukkit.block.Block block = world.getBlockAt(baseX + dx, baseY + dy, baseZ + dz);
                    if (!config().ownsBlockStrict(block.getX(), block.getZ())) continue;
                    if (dy == -1) {
                        block.setType(Material.SMOOTH_STONE, false);
                    } else {
                        block.setType(Material.AIR, false);
                    }
                    publishTestBlock(block, "testportal-clear");
                }
            }
        }
    }

    private int buildPortalTestScene(World world, int baseX, int baseY, int baseZ, Axis axis) {
        int placed = 0;
        placed += placePortalFrame(world, baseX, baseY, baseZ, axis);
        placed += buildPortalSideScene(world, baseX, baseY, baseZ, axis, 1);
        placed += buildPortalSideScene(world, baseX, baseY, baseZ, axis, -1);
        return placed;
    }

    private int placePortalFrame(World world, int baseX, int baseY, int baseZ, Axis axis) {
        int placed = 0;
        for (int u = 0; u <= 3; u++) {
            for (int v = 0; v <= 4; v++) {
                boolean frame = u == 0 || u == 3 || v == 0 || v == 4;
                int x = axis == Axis.X ? baseX + u : baseX;
                int z = axis == Axis.X ? baseZ : baseZ + u;
                int y = baseY + v;
                if (frame) {
                    placed += setTestMaterial(world, x, y, z, Material.OBSIDIAN, "testportal-frame");
                } else {
                    placed += setNetherPortalBlock(world, x, y, z, axis);
                }
            }
        }
        return placed;
    }

    private int buildPortalSideScene(World world, int baseX, int baseY, int baseZ, Axis axis, int side) {
        boolean nether = "minecraft:the_nether".equalsIgnoreCase(config().dimension);
        Material floor = nether ? Material.NETHERRACK : Material.SMOOTH_STONE;
        Material wall = side > 0 ? (nether ? Material.BLACKSTONE : Material.BOOKSHELF) : (nether ? Material.CRIMSON_PLANKS : Material.OAK_PLANKS);
        Material marker = nether ? Material.GLOWSTONE : Material.DIAMOND_BLOCK;
        int placed = 0;
        for (int depth = 1; depth <= 6; depth++) {
            for (int lateral = -2; lateral <= 5; lateral++) {
                int[] pos = portalRelative(baseX, baseY, baseZ, axis, lateral, -1, side * depth);
                placed += setTestMaterial(world, pos[0], pos[1], pos[2], floor, "testportal-floor");
            }
        }
        for (int depth = 1; depth <= 6; depth++) {
            for (int y = 0; y <= 4; y++) {
                int[] left = portalRelative(baseX, baseY, baseZ, axis, -2, y, side * depth);
                int[] right = portalRelative(baseX, baseY, baseZ, axis, 5, y, side * depth);
                placed += setTestMaterial(world, left[0], left[1], left[2], wall, "testportal-side");
                placed += setTestMaterial(world, right[0], right[1], right[2], wall, "testportal-side");
            }
        }
        for (int y = 1; y <= 3; y++) {
            int[] markerPos = portalRelative(baseX, baseY, baseZ, axis, side > 0 ? 4 : -1, y, side * 3);
            placed += setTestMaterial(world, markerPos[0], markerPos[1], markerPos[2], marker, "testportal-marker");
        }
        return placed;
    }

    private int[] portalRelative(int baseX, int baseY, int baseZ, Axis axis, int lateral, int yOffset, int normalOffset) {
        if (axis == Axis.X) {
            return new int[] { baseX + lateral, baseY + yOffset, baseZ + normalOffset };
        }
        return new int[] { baseX + normalOffset, baseY + yOffset, baseZ + lateral };
    }

    private int setNetherPortalBlock(World world, int x, int y, int z, Axis axis) {
        if (!config().ownsBlockStrict(x, z) || y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return 0;
        }
        BlockData data = Bukkit.createBlockData(Material.NETHER_PORTAL);
        if (data instanceof Orientable orientable) {
            orientable.setAxis(axis);
        }
        org.bukkit.block.Block block = world.getBlockAt(x, y, z);
        block.setBlockData(data, false);
        publishTestBlock(block, "testportal-portal");
        return 1;
    }

    private int setTestMaterial(World world, int x, int y, int z, Material material, String reason) {
        if (!config().ownsBlockStrict(x, z) || y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return 0;
        }
        org.bukkit.block.Block block = world.getBlockAt(x, y, z);
        block.setType(material, false);
        publishTestBlock(block, reason);
        return 1;
    }

    private void publishTestBlock(org.bukkit.block.Block block, String reason) {
        chunkDirtyMarker.mark(block.getChunk().getX(), block.getChunk().getZ());
        blockDeltaPublisher.publish(block.getX(), block.getY(), block.getZ(), blockDataKey(block), reason);
    }

    private TestBlockOrigin resolveTestBlockOrigin(CommandSender sender, String[] args, int argOffset, World world) {
        if (args.length >= argOffset + 3) {
            try {
                int x = Integer.parseInt(args[argOffset]);
                int y = Integer.parseInt(args[argOffset + 1]);
                int z = Integer.parseInt(args[argOffset + 2]);
                return new TestBlockOrigin(clampTestX(x), clampBuildY(world, y), clampTestZ(z));
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        int x;
        int z;
        if (sender instanceof Player player && player.getWorld().equals(world)) {
            Location location = player.getLocation();
            x = clampTestX(location.getBlockX() + 4);
            z = clampTestZ(location.getBlockZ());
        } else {
            x = clampTestX(config().bounds.minX() <= 4 && config().bounds.maxX() >= 4 ? 4 : config().bounds.minX() + 8);
            z = clampTestZ(config().bounds.minZ() <= 0 && config().bounds.maxZ() >= 0 ? 0 : config().bounds.minZ() + 8);
        }
        int y = Math.max(world.getMinHeight() + 2, Math.min(world.getMaxHeight() - 4, world.getHighestBlockYAt(x, z) + 2));
        return new TestBlockOrigin(x, y, z);
    }

    private int clampTestX(int x) {
        int min = config().bounds.minX() + 2;
        int max = config().bounds.maxX() - 38;
        if (max < min) return x;
        return Math.max(min, Math.min(max, x));
    }

    private int clampTestZ(int z) {
        int min = config().bounds.minZ() + 2;
        int max = config().bounds.maxZ() - 38;
        if (max < min) return z;
        return Math.max(min, Math.min(max, z));
    }

    private static int clampBuildY(World world, int y) {
        return Math.max(world.getMinHeight() + 2, Math.min(world.getMaxHeight() - 4, y));
    }

    private void clearTestBlockArea(World world, int baseX, int baseY, int baseZ) {
        for (int dx = -2; dx <= 36; dx++) {
            for (int dz = -2; dz <= 36; dz++) {
                for (int dy = -1; dy <= 4; dy++) {
                    org.bukkit.block.Block block = world.getBlockAt(baseX + dx, baseY + dy, baseZ + dz);
                    if (!config().ownsBlockStrict(block.getX(), block.getZ())) continue;
                    if (dy == -1) {
                        block.setType(Material.SMOOTH_STONE, false);
                    } else {
                        block.setType(Material.AIR, false);
                    }
                    chunkDirtyMarker.mark(block.getChunk().getX(), block.getChunk().getZ());
                    blockDeltaPublisher.publish(block.getX(), block.getY(), block.getZ(), blockDataKey(block), "testblocks-clear");
                }
            }
        }
    }

    private int buildBlockStateTestPlatform(World world, int baseX, int baseY, int baseZ) {
        int placed = 0;
        placed += placeDoorTest(world, baseX + 1, baseY, baseZ + 1, Material.OAK_DOOR, BlockFace.NORTH, false);
        placed += placeDoorTest(world, baseX + 3, baseY, baseZ + 1, Material.BIRCH_DOOR, BlockFace.EAST, true);
        placed += placeDoorTest(world, baseX + 5, baseY, baseZ + 1, Material.SPRUCE_DOOR, BlockFace.SOUTH, false);
        placed += placeDoorTest(world, baseX + 7, baseY, baseZ + 1, Material.DARK_OAK_DOOR, BlockFace.WEST, true);

        placed += placeTrapDoorTest(world, baseX + 10, baseY, baseZ + 1, Material.OAK_TRAPDOOR, BlockFace.NORTH, Bisected.Half.BOTTOM, false);
        placed += placeTrapDoorTest(world, baseX + 12, baseY, baseZ + 1, Material.OAK_TRAPDOOR, BlockFace.SOUTH, Bisected.Half.TOP, true);
        placed += placeGateTest(world, baseX + 14, baseY, baseZ + 1, Material.OAK_FENCE_GATE, BlockFace.NORTH, false);
        placed += placeGateTest(world, baseX + 16, baseY, baseZ + 1, Material.SPRUCE_FENCE_GATE, BlockFace.EAST, true);

        placed += placeSlabTest(world, baseX + 1, baseY, baseZ + 5, Material.OAK_SLAB, Slab.Type.BOTTOM, false);
        placed += placeSlabTest(world, baseX + 3, baseY, baseZ + 5, Material.OAK_SLAB, Slab.Type.TOP, false);
        placed += placeSlabTest(world, baseX + 5, baseY, baseZ + 5, Material.OAK_SLAB, Slab.Type.DOUBLE, false);
        placed += placeSlabTest(world, baseX + 7, baseY, baseZ + 5, Material.STONE_SLAB, Slab.Type.BOTTOM, true);

        placed += placeStairTest(world, baseX + 10, baseY, baseZ + 5, Material.OAK_STAIRS, BlockFace.NORTH, Bisected.Half.BOTTOM, Stairs.Shape.STRAIGHT);
        placed += placeStairTest(world, baseX + 12, baseY, baseZ + 5, Material.OAK_STAIRS, BlockFace.EAST, Bisected.Half.TOP, Stairs.Shape.STRAIGHT);
        placed += placeStairTest(world, baseX + 14, baseY, baseZ + 5, Material.BRICK_STAIRS, BlockFace.SOUTH, Bisected.Half.BOTTOM, Stairs.Shape.INNER_LEFT);
        placed += placeStairTest(world, baseX + 16, baseY, baseZ + 5, Material.BRICK_STAIRS, BlockFace.WEST, Bisected.Half.BOTTOM, Stairs.Shape.OUTER_RIGHT);

        placed += placeOrientableTest(world, baseX + 1, baseY, baseZ + 9, Material.OAK_LOG, Axis.X);
        placed += placeOrientableTest(world, baseX + 3, baseY, baseZ + 9, Material.OAK_LOG, Axis.Y);
        placed += placeOrientableTest(world, baseX + 5, baseY, baseZ + 9, Material.OAK_LOG, Axis.Z);
        placed += placeDirectionalTest(world, baseX + 7, baseY, baseZ + 9, Material.FURNACE, BlockFace.NORTH);
        placed += placeDirectionalTest(world, baseX + 9, baseY, baseZ + 9, Material.CHEST, BlockFace.EAST);

        placed += placeLeverTest(world, baseX + 12, baseY, baseZ + 9, BlockFace.UP, FaceAttachable.AttachedFace.FLOOR, false);
        placed += placeLeverTest(world, baseX + 14, baseY, baseZ + 9, BlockFace.NORTH, FaceAttachable.AttachedFace.WALL, true);
        placed += placeButtonTest(world, baseX + 16, baseY, baseZ + 9, Material.OAK_BUTTON, BlockFace.NORTH, FaceAttachable.AttachedFace.WALL, false);
        placed += placeButtonTest(world, baseX + 18, baseY, baseZ + 9, Material.STONE_BUTTON, BlockFace.UP, FaceAttachable.AttachedFace.FLOOR, true);

        placed += placeBedTest(world, baseX + 1, baseY, baseZ + 13, Material.RED_BED, BlockFace.EAST);
        placed += placeBisectedPlantTest(world, baseX + 5, baseY, baseZ + 13, Material.LARGE_FERN);
        placed += placeBisectedPlantTest(world, baseX + 7, baseY, baseZ + 13, Material.SUNFLOWER);
        placed += placeDirectionalTest(world, baseX + 10, baseY, baseZ + 13, Material.LADDER, BlockFace.NORTH);
        placed += placeRotatableTest(world, baseX + 12, baseY, baseZ + 13, Material.OAK_SIGN, BlockFace.SOUTH);
        placed += placeHangableTest(world, baseX + 14, baseY, baseZ + 13, Material.LANTERN, false);
        placed += placeHangableTest(world, baseX + 16, baseY, baseZ + 13, Material.LANTERN, true);

        // One explicit waterlogged case. This catches whether full block-data strings preserve
        // waterlogged=true across snapshots/restarts.
        placed += placeTrapDoorTest(world, baseX + 19, baseY, baseZ + 13, Material.SPRUCE_TRAPDOOR, BlockFace.EAST, Bisected.Half.BOTTOM, false, true);

        placed += buildGuiBlockTestGrid(world, baseX, baseY, baseZ + 18);

        return placed;
    }

    private int buildGuiBlockTestGrid(World world, int baseX, int baseY, int baseZ) {
        int placed = 0;

        // Paper-backed today: these are Bukkit Container block entities. The gateway opens them as
        // Paper-authoritative mesh container windows, now using block-specific vanilla window types
        // where Minestom exposes them, and writes contents back to the real Paper block.
        placed += placeGuiBlockTest(world, baseX + 1, baseY, baseZ + 1, Material.CHEST, BlockFace.NORTH, "SM Chest", true);
        placed += placeGuiBlockTest(world, baseX + 4, baseY, baseZ + 1, Material.TRAPPED_CHEST, BlockFace.NORTH, "SM Trapped Chest", true);
        placed += placeGuiBlockTest(world, baseX + 7, baseY, baseZ + 1, Material.BARREL, BlockFace.NORTH, "SM Barrel", true);
        placed += placeGuiBlockTest(world, baseX + 10, baseY, baseZ + 1, Material.SHULKER_BOX, BlockFace.NORTH, "SM Shulker", true);
        placed += placeGuiBlockTest(world, baseX + 13, baseY, baseZ + 1, Material.WHITE_SHULKER_BOX, BlockFace.NORTH, "SM White Shulker", true);

        placed += placeGuiBlockTest(world, baseX + 1, baseY, baseZ + 5, Material.FURNACE, BlockFace.NORTH, "SM Furnace", true);
        placed += placeGuiBlockTest(world, baseX + 4, baseY, baseZ + 5, Material.BLAST_FURNACE, BlockFace.NORTH, "SM Blast Furnace", true);
        placed += placeGuiBlockTest(world, baseX + 7, baseY, baseZ + 5, Material.SMOKER, BlockFace.NORTH, "SM Smoker", true);
        placed += placeGuiBlockTest(world, baseX + 10, baseY, baseZ + 5, Material.BREWING_STAND, BlockFace.NORTH, "SM Brewing Stand", true);
        placed += placeGuiBlockTest(world, baseX + 13, baseY, baseZ + 5, Material.HOPPER, BlockFace.NORTH, "SM Hopper", true);

        placed += placeGuiBlockTest(world, baseX + 1, baseY, baseZ + 9, Material.DISPENSER, BlockFace.NORTH, "SM Dispenser", true);
        placed += placeGuiBlockTest(world, baseX + 4, baseY, baseZ + 9, Material.DROPPER, BlockFace.NORTH, "SM Dropper", true);
        placed += placeGuiBlockTest(world, baseX + 7, baseY, baseZ + 9, Material.CRAFTER, BlockFace.NORTH, "SM Crafter", true);
        placed += placeGuiBlockTest(world, baseX + 10, baseY, baseZ + 9, Material.LECTERN, BlockFace.NORTH, "SM Lectern", false);
        placed += placeGuiBlockTest(world, baseX + 13, baseY, baseZ + 9, Material.ENDER_CHEST, BlockFace.NORTH, "SM Ender Chest", false);

        // Visual GUI shell cases. These have client GUIs in vanilla but are not simple Bukkit
        // Container block entities in this bridge. The gateway now opens a correct-looking local
        // read-only window shell for them; their special server-side logic remains per-block future work.
        placed += placeGuiBlockTest(world, baseX + 1, baseY, baseZ + 13, Material.CRAFTING_TABLE, BlockFace.NORTH, "SM Crafting Table", false);
        placed += placeGuiBlockTest(world, baseX + 4, baseY, baseZ + 13, Material.CARTOGRAPHY_TABLE, BlockFace.NORTH, "SM Cartography", false);
        placed += placeGuiBlockTest(world, baseX + 7, baseY, baseZ + 13, Material.SMITHING_TABLE, BlockFace.NORTH, "SM Smithing", false);
        placed += placeGuiBlockTest(world, baseX + 10, baseY, baseZ + 13, Material.STONECUTTER, BlockFace.NORTH, "SM Stonecutter", false);
        placed += placeGuiBlockTest(world, baseX + 13, baseY, baseZ + 13, Material.GRINDSTONE, BlockFace.NORTH, "SM Grindstone", false);

        placed += placeGuiBlockTest(world, baseX + 1, baseY, baseZ + 17, Material.LOOM, BlockFace.NORTH, "SM Loom", false);
        placed += placeGuiBlockTest(world, baseX + 4, baseY, baseZ + 17, Material.ANVIL, BlockFace.NORTH, "SM Anvil", false);
        placed += placeGuiBlockTest(world, baseX + 7, baseY, baseZ + 17, Material.ENCHANTING_TABLE, BlockFace.NORTH, "SM Enchanting", false);
        placed += placeGuiBlockTest(world, baseX + 10, baseY, baseZ + 17, Material.BEACON, BlockFace.NORTH, "SM Beacon", false);
        // Jukebox intentionally omitted from GUI expectations: vanilla jukeboxes do not open a window.

        return placed;
    }

    private int placeGuiBlockTest(World world, int x, int y, int z, Material material, BlockFace facing, String customName, boolean seedInventory) {
        BlockData data = Bukkit.createBlockData(material);
        if (data instanceof Directional directional) {
            setFacingIfAllowed(directional, facing);
        } else if (data instanceof Rotatable rotatable) {
            setRotationIfAllowed(rotatable, facing);
        }
        setTestBlock(world, x, y, z, data);

        org.bukkit.block.Block block = world.getBlockAt(x, y, z);
        org.bukkit.block.BlockState state = block.getState();
        if (state instanceof Container container && isMeshInventoryContainerMaterial(block.getType())) {
            if (customName != null && !customName.isBlank()) {
                container.setCustomName(customName);
            }
            if (seedInventory) {
                seedTestContainerInventory(container.getInventory(), material);
            }
            container.update(true, false);
            chunkDirtyMarker.mark(block.getChunk().getX(), block.getChunk().getZ());
            blockEntityRevisionBumper.bump(block);
            BlockEntitySnapshot snapshot = blockEntitySnapshotProvider.snapshot(block);
            if (snapshot != null) {
                blockEntityDeltaPublisher.publish(BlockEntityDelta.upsert(
                        config().shardId,
                        blockEntityDeltaSequence.getAsLong(),
                        snapshot,
                        "testblocks-gui"));
            }
        }
        return 1;
    }

    private void seedTestContainerInventory(Inventory inventory, Material sourceBlock) {
        if (inventory == null || inventory.getSize() <= 0) {
            return;
        }
        inventory.clear();
        setTestInventoryItem(inventory, 0, new ItemStack(Material.OAK_PLANKS, 16));
        if (inventory.getSize() > 1) {
            setTestInventoryItem(inventory, 1, new ItemStack(Material.COBBLESTONE, 32));
        }
        if (inventory.getSize() > 2) {
            setTestInventoryItem(inventory, 2, new ItemStack(Material.IRON_INGOT, 8));
        }
        if (inventory.getSize() > 3) {
            setTestInventoryItem(inventory, inventory.getSize() - 1, new ItemStack(Material.DIAMOND, 1));
        }

        // Furnace-like containers have meaningful special slots. They now open through a
        // block-specific window on the gateway, and seeding catches slot persistence/write-back.
        if (sourceBlock == Material.FURNACE || sourceBlock == Material.BLAST_FURNACE || sourceBlock == Material.SMOKER) {
            inventory.clear();
            setTestInventoryItem(inventory, 0, new ItemStack(Material.RAW_IRON, 3));
            if (inventory.getSize() > 1) {
                setTestInventoryItem(inventory, 1, new ItemStack(Material.COAL, 4));
            }
        } else if (sourceBlock == Material.BREWING_STAND) {
            inventory.clear();
            setTestInventoryItem(inventory, 0, new ItemStack(Material.POTION, 1));
            if (inventory.getSize() > 1) {
                setTestInventoryItem(inventory, 1, new ItemStack(Material.POTION, 1));
            }
            if (inventory.getSize() > 3) {
                setTestInventoryItem(inventory, 3, new ItemStack(Material.NETHER_WART, 1));
            }
            if (inventory.getSize() > 4) {
                setTestInventoryItem(inventory, 4, new ItemStack(Material.BLAZE_POWDER, 2));
            }
        }
    }

    private void setTestInventoryItem(Inventory inventory, int slot, ItemStack stack) {
        if (inventory == null || stack == null || slot < 0 || slot >= inventory.getSize()) {
            return;
        }
        inventory.setItem(slot, stack);
    }

    private int placeDoorTest(World world, int x, int y, int z, Material material, BlockFace facing, boolean open) {
        BlockData lowerData = Bukkit.createBlockData(material);
        BlockData upperData = Bukkit.createBlockData(material);
        if (lowerData instanceof Door lower && upperData instanceof Door upper) {
            lower.setHalf(Bisected.Half.BOTTOM);
            lower.setFacing(facing);
            lower.setOpen(open);
            lower.setPowered(false);
            upper.setHalf(Bisected.Half.TOP);
            upper.setFacing(facing);
            upper.setOpen(open);
            upper.setPowered(false);
            upper.setHinge(lower.getHinge());
            setTestBlock(world, x, y, z, lower);
            setTestBlock(world, x, y + 1, z, upper);
            return 2;
        }
        return 0;
    }

    private int placeBedTest(World world, int x, int y, int z, Material material, BlockFace facing) {
        BlockData footData = Bukkit.createBlockData(material);
        BlockData headData = Bukkit.createBlockData(material);
        if (footData instanceof Bed foot && headData instanceof Bed head) {
            foot.setPart(Bed.Part.FOOT);
            foot.setFacing(facing);
            head.setPart(Bed.Part.HEAD);
            head.setFacing(facing);
            setTestBlock(world, x, y, z, foot);
            setTestBlock(world, x + facing.getModX(), y, z + facing.getModZ(), head);
            return 2;
        }
        return 0;
    }

    private int placeBisectedPlantTest(World world, int x, int y, int z, Material material) {
        BlockData lowerData = Bukkit.createBlockData(material);
        BlockData upperData = Bukkit.createBlockData(material);
        if (lowerData instanceof Bisected lower && upperData instanceof Bisected upper) {
            lower.setHalf(Bisected.Half.BOTTOM);
            upper.setHalf(Bisected.Half.TOP);
            setTestBlock(world, x, y, z, lower);
            setTestBlock(world, x, y + 1, z, upper);
            return 2;
        }
        return 0;
    }

    private int placeTrapDoorTest(World world, int x, int y, int z, Material material, BlockFace facing, Bisected.Half half, boolean open) {
        return placeTrapDoorTest(world, x, y, z, material, facing, half, open, false);
    }

    private int placeTrapDoorTest(World world, int x, int y, int z, Material material, BlockFace facing, Bisected.Half half, boolean open, boolean waterlogged) {
        BlockData data = Bukkit.createBlockData(material);
        if (data instanceof TrapDoor trapDoor) {
            trapDoor.setFacing(facing);
            trapDoor.setHalf(half);
            trapDoor.setOpen(open);
            trapDoor.setPowered(false);
            trapDoor.setWaterlogged(waterlogged);
            setTestBlock(world, x, y, z, trapDoor);
            return 1;
        }
        return 0;
    }

    private int placeGateTest(World world, int x, int y, int z, Material material, BlockFace facing, boolean open) {
        BlockData data = Bukkit.createBlockData(material);
        if (data instanceof Gate gate) {
            gate.setFacing(facing);
            gate.setOpen(open);
            gate.setPowered(false);
            setTestBlock(world, x, y, z, gate);
            return 1;
        }
        return 0;
    }

    private int placeSlabTest(World world, int x, int y, int z, Material material, Slab.Type type, boolean waterlogged) {
        BlockData data = Bukkit.createBlockData(material);
        if (data instanceof Slab slab) {
            slab.setType(type);
            slab.setWaterlogged(waterlogged);
            setTestBlock(world, x, y, z, slab);
            return 1;
        }
        return 0;
    }

    private int placeStairTest(World world, int x, int y, int z, Material material, BlockFace facing, Bisected.Half half, Stairs.Shape shape) {
        BlockData data = Bukkit.createBlockData(material);
        if (data instanceof Stairs stairs) {
            stairs.setFacing(facing);
            stairs.setHalf(half);
            stairs.setShape(shape);
            stairs.setWaterlogged(false);
            setTestBlock(world, x, y, z, stairs);
            return 1;
        }
        return 0;
    }

    private int placeOrientableTest(World world, int x, int y, int z, Material material, Axis axis) {
        BlockData data = Bukkit.createBlockData(material);
        if (data instanceof Orientable orientable) {
            orientable.setAxis(axis);
            setTestBlock(world, x, y, z, orientable);
            return 1;
        }
        return 0;
    }

    private int placeDirectionalTest(World world, int x, int y, int z, Material material, BlockFace facing) {
        BlockData data = Bukkit.createBlockData(material);
        if (data instanceof Directional directional) {
            setFacingIfAllowed(directional, facing);
            setTestBlock(world, x, y, z, directional);
            return 1;
        }
        return 0;
    }

    private int placeRotatableTest(World world, int x, int y, int z, Material material, BlockFace face) {
        BlockData data = Bukkit.createBlockData(material);
        if (data instanceof Rotatable rotatable) {
            setRotationIfAllowed(rotatable, face);
            setTestBlock(world, x, y, z, rotatable);
            return 1;
        }
        return 0;
    }

    private int placeHangableTest(World world, int x, int y, int z, Material material, boolean hanging) {
        BlockData data = Bukkit.createBlockData(material);
        if (data instanceof Hangable hangable) {
            hangable.setHanging(hanging);
            setTestBlock(world, x, y, z, hangable);
            return 1;
        }
        return 0;
    }

    private int placeLeverTest(World world, int x, int y, int z, BlockFace facing, FaceAttachable.AttachedFace attachedFace, boolean powered) {
        BlockData data = Bukkit.createBlockData(Material.LEVER);
        if (data instanceof Switch sw) {
            sw.setAttachedFace(attachedFace);
            setFacingIfAllowed(sw, facing);
            sw.setPowered(powered);
            setTestBlock(world, x, y, z, sw);
            return 1;
        }
        return 0;
    }

    private int placeButtonTest(World world, int x, int y, int z, Material material, BlockFace facing, FaceAttachable.AttachedFace attachedFace, boolean powered) {
        BlockData data = Bukkit.createBlockData(material);
        if (data instanceof Switch sw) {
            sw.setAttachedFace(attachedFace);
            setFacingIfAllowed(sw, facing);
            sw.setPowered(powered);
            setTestBlock(world, x, y, z, sw);
            return 1;
        }
        return 0;
    }

    private void setTestBlock(World world, int x, int y, int z, BlockData data) {
        if (!config().ownsBlockStrict(x, z)) {
            return;
        }
        if (y < world.getMinHeight() || y >= world.getMaxHeight()) {
            return;
        }
        org.bukkit.block.Block block = world.getBlockAt(x, y, z);
        block.setBlockData(data, false);
        chunkDirtyMarker.mark(block.getChunk().getX(), block.getChunk().getZ());
        blockDeltaPublisher.publish(block.getX(), block.getY(), block.getZ(), blockDataKey(block), "testblocks");
    }


    private static void setFacingIfAllowed(Directional directional, BlockFace facing) {
        if (directional != null && facing != null && directional.getFaces().contains(facing)) {
            directional.setFacing(facing);
        }
    }

    private static void setRotationIfAllowed(Rotatable rotatable, BlockFace face) {
        if (rotatable == null || face == null) {
            return;
        }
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

    private static boolean isMeshInventoryContainerMaterial(Material material) {
        if (material == null) {
            return false;
        }
        return switch (material) {
            case CHEST, TRAPPED_CHEST, BARREL, SHULKER_BOX, WHITE_SHULKER_BOX, ORANGE_SHULKER_BOX, MAGENTA_SHULKER_BOX,
                    LIGHT_BLUE_SHULKER_BOX, YELLOW_SHULKER_BOX, LIME_SHULKER_BOX, PINK_SHULKER_BOX, GRAY_SHULKER_BOX,
                    LIGHT_GRAY_SHULKER_BOX, CYAN_SHULKER_BOX, PURPLE_SHULKER_BOX, BLUE_SHULKER_BOX, BROWN_SHULKER_BOX,
                    GREEN_SHULKER_BOX, RED_SHULKER_BOX, BLACK_SHULKER_BOX, FURNACE, BLAST_FURNACE, SMOKER, BREWING_STAND,
                    HOPPER, DISPENSER, DROPPER, CRAFTER -> true;
            default -> false;
        };
    }

    private record TestBlockOrigin(int x, int y, int z) {}

}
