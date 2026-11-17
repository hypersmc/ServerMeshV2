package com.servermesh.paper.portal;

import com.servermesh.common.world.MeshDimension;
import com.servermesh.common.world.PortalResolveRequest;
import com.servermesh.common.world.PortalResolveResponse;
import com.servermesh.paper.config.PaperNodeConfig;

import org.bukkit.Axis;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Orientable;
import org.bukkit.plugin.Plugin;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Paper-backed portal destination resolver.
 *
 * The gateway decides that a vanilla client should transfer dimensions, but it
 * must not invent target-world state. This service lets the target Paper shard
 * load the real target chunk, find an existing portal when one is nearby, create
 * a simple Nether destination portal when configured, and return a safe landing
 * pose for the gateway to use.
 */
public final class PaperPortalService {
    private final Plugin plugin;
    private final Supplier<PaperNodeConfig> configSupplier;
    private final Supplier<World> worldSupplier;
    private final ChunkToucher chunkToucher;
    private final ChunkDirtyMarker dirtyMarker;

    public PaperPortalService(Plugin plugin,
                              Supplier<PaperNodeConfig> configSupplier,
                              Supplier<World> worldSupplier,
                              ChunkToucher chunkToucher,
                              ChunkDirtyMarker dirtyMarker) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.worldSupplier = Objects.requireNonNull(worldSupplier, "worldSupplier");
        this.chunkToucher = chunkToucher;
        this.dirtyMarker = dirtyMarker;
    }

    public PortalResolveResponse resolve(PortalResolveRequest request) {
        if (request == null) {
            PaperNodeConfig cfg = configSupplier.get();
            return PortalResolveResponse.fail(cfg.dimension, "missing portal resolve request");
        }
        PaperNodeConfig config = configSupplier.get();
        String targetDimension = MeshDimension.normalize(request.targetDimension());
        if (!config.dimension.equals(targetDimension)) {
            return PortalResolveResponse.fail(config.dimension,
                    "target shard serves " + config.dimension + " not " + targetDimension);
        }

        World world = worldSupplier.get();
        if (world == null) {
            return PortalResolveResponse.fail(config.dimension, "configured Paper world is not loaded: " + config.worldName);
        }

        int requestedBlockX = floor(request.requestedX());
        int requestedBlockZ = floor(request.requestedZ());
        int requestedBlockY = clampY(world, floor(request.requestedY()));
        int chunkX = Math.floorDiv(requestedBlockX, 16);
        int chunkZ = Math.floorDiv(requestedBlockZ, 16);
        if (!config.ownsChunkWithOverlap(chunkX, chunkZ)) {
            return PortalResolveResponse.fail(config.dimension,
                    "portal destination outside shard bounds: chunk " + chunkX + "," + chunkZ);
        }

        if (config.loadChunksOnDemand) {
            world.loadChunk(chunkX, chunkZ, true);
        }
        touchChunk(chunkX, chunkZ, "portal-resolve");

        String portalType = request.portalType() == null ? "nether" : request.portalType().toLowerCase();
        if ("nether".equals(portalType)) {
            PortalSpot existing = findExistingNetherPortal(world, requestedBlockX, requestedBlockY, requestedBlockZ,
                    config.portalResolveSearchRadiusBlocks, config.portalResolveVerticalSearchBlocks,
                    request.sourcePortalNormalX(), request.sourcePortalNormalZ(), request.sourcePortalAxis(), request.yaw());
            if (existing != null) {
                return responseAt(config.dimension, existing.landing(), request, true, false, "existing Paper nether portal", existing.surface());
            }
            if (config.portalAutoCreateNetherPortals && request.allowCreate()) {
                PortalSpot created = createSimpleNetherPortal(world, requestedBlockX, requestedBlockY, requestedBlockZ,
                        request.sourcePortalNormalX(), request.sourcePortalNormalZ(), request.sourcePortalAxis(), request.yaw());
                if (created != null) {
                    return responseAt(config.dimension, created.landing(), request, false, true, "created Paper nether portal destination", created.surface());
                }
            }
        }

        Location safe = findSafeLanding(world, requestedBlockX, requestedBlockY, requestedBlockZ, config.portalResolveVerticalSearchBlocks);
        if (safe == null) {
            return PortalResolveResponse.fail(config.dimension, "no safe portal landing near requested target");
        }
        return responseAt(config.dimension, safe, request, false, false, "Paper safe landing near requested portal target", null);
    }

    private PortalSpot findExistingNetherPortal(World world,
                                                int centerX,
                                                int centerY,
                                                int centerZ,
                                                int radius,
                                                int verticalRadius,
                                                int preferredNormalX,
                                                int preferredNormalZ,
                                                String sourcePortalAxis,
                                                float requestedYaw) {
        int minY = Math.max(world.getMinHeight(), centerY - Math.max(8, verticalRadius));
        int maxY = Math.min(world.getMaxHeight() - 1, centerY + Math.max(8, verticalRadius));
        PortalSpot best = null;
        double bestDistance = Double.MAX_VALUE;
        int stepRadius = Math.max(0, radius);
        for (int x = centerX - stepRadius; x <= centerX + stepRadius; x++) {
            for (int z = centerZ - stepRadius; z <= centerZ + stepRadius; z++) {
                int cx = Math.floorDiv(x, 16);
                int cz = Math.floorDiv(z, 16);
                if (!world.isChunkLoaded(cx, cz)) {
                    world.loadChunk(cx, cz, true);
                }
                for (int y = minY; y <= maxY; y++) {
                    Block block = world.getBlockAt(x, y, z);
                    if (block.getType() != Material.NETHER_PORTAL) continue;
                    Location landing = safeLandingNearPortalBlock(block, preferredNormalX, preferredNormalZ, sourcePortalAxis, requestedYaw);
                    if (landing == null) continue;
                    PortalSurface surface = collectNetherPortalSurface(block);
                    if (surface == null) continue;
                    double distance = distanceSquared(centerX + 0.5D, centerY, centerZ + 0.5D, landing.getX(), landing.getY(), landing.getZ());
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = new PortalSpot(landing, surface);
                    }
                }
            }
        }
        return best;
    }

    private PortalSpot createSimpleNetherPortal(World world,
                                                int requestedX,
                                                int requestedY,
                                                int requestedZ,
                                                int preferredNormalX,
                                                int preferredNormalZ,
                                                String sourcePortalAxis,
                                                float requestedYaw) {
        String axis = portalAxisForRequestedSide(preferredNormalX, preferredNormalZ, sourcePortalAxis, requestedYaw);
        Location base = findPortalBuildBase(world, requestedX, requestedY, requestedZ, axis);
        if (base == null) {
            return null;
        }
        int x = base.getBlockX();
        int y = base.getBlockY();
        int z = base.getBlockZ();

        if ("x".equals(axis)) {
            for (int dy = 0; dy <= 4; dy++) {
                for (int dx = 0; dx <= 3; dx++) {
                    Block block = world.getBlockAt(x + dx, y + dy, z);
                    boolean frame = dy == 0 || dy == 4 || dx == 0 || dx == 3;
                    setPortalOrFrame(block, frame, Axis.X);
                    markDirty(block.getX(), block.getZ());
                }
            }
            touchChunk(Math.floorDiv(x, 16), Math.floorDiv(z, 16), "portal-create");
            Location landing = preferredLandingForCreatedPortal(world, axis, x, y, z, preferredNormalX, preferredNormalZ);
            PortalSurface surface = collectNetherPortalSurface(world.getBlockAt(x + 1, y + 1, z));
            return new PortalSpot(landing, surface);
        }

        for (int dy = 0; dy <= 4; dy++) {
            for (int dz = 0; dz <= 3; dz++) {
                Block block = world.getBlockAt(x, y + dy, z + dz);
                boolean frame = dy == 0 || dy == 4 || dz == 0 || dz == 3;
                setPortalOrFrame(block, frame, Axis.Z);
                markDirty(block.getX(), block.getZ());
            }
        }
        touchChunk(Math.floorDiv(x, 16), Math.floorDiv(z, 16), "portal-create");
        Location landing = preferredLandingForCreatedPortal(world, axis, x, y, z, preferredNormalX, preferredNormalZ);
        PortalSurface surface = collectNetherPortalSurface(world.getBlockAt(x, y + 1, z + 1));
        return new PortalSpot(landing, surface);
    }

    private void setPortalOrFrame(Block block, boolean frame, Axis axis) {
        if (frame) {
            block.setType(Material.OBSIDIAN, false);
            return;
        }
        BlockData data = Material.NETHER_PORTAL.createBlockData();
        if (data instanceof Orientable orientable) {
            orientable.setAxis(axis);
            block.setBlockData(orientable, false);
        } else {
            block.setType(Material.NETHER_PORTAL, false);
        }
    }

    private String portalAxisForRequestedSide(int preferredNormalX, int preferredNormalZ, String sourcePortalAxis, float requestedYaw) {
        String axis = normalizeAxis(sourcePortalAxis);
        if (!axis.isEmpty()) {
            return axis;
        }
        if (preferredNormalX != 0) {
            return "z";
        }
        if (preferredNormalZ != 0) {
            return "x";
        }
        double yaw = Math.toRadians(requestedYaw);
        double lookX = -Math.sin(yaw);
        double lookZ = Math.cos(yaw);
        return Math.abs(lookX) >= Math.abs(lookZ) ? "z" : "x";
    }

    private Location preferredLandingForCreatedPortal(World world,
                                                      String axis,
                                                      int x,
                                                      int y,
                                                      int z,
                                                      int preferredNormalX,
                                                      int preferredNormalZ) {
        java.util.List<Location> candidates = new java.util.ArrayList<>();
        if ("x".equals(axis)) {
            if (preferredNormalZ > 0) candidates.add(new Location(world, x + 1.5D, y + 1.0D, z + 1.5D));
            if (preferredNormalZ < 0) candidates.add(new Location(world, x + 1.5D, y + 1.0D, z - 0.5D));
            candidates.add(new Location(world, x + 1.5D, y + 1.0D, z - 0.5D));
            candidates.add(new Location(world, x + 1.5D, y + 1.0D, z + 1.5D));
            candidates.add(new Location(world, x + 1.5D, y + 1.0D, z + 0.5D));
        } else {
            if (preferredNormalX > 0) candidates.add(new Location(world, x + 1.5D, y + 1.0D, z + 1.5D));
            if (preferredNormalX < 0) candidates.add(new Location(world, x - 0.5D, y + 1.0D, z + 1.5D));
            candidates.add(new Location(world, x - 0.5D, y + 1.0D, z + 1.5D));
            candidates.add(new Location(world, x + 1.5D, y + 1.0D, z + 1.5D));
            candidates.add(new Location(world, x + 0.5D, y + 1.0D, z + 1.5D));
        }
        for (Location candidate : candidates) {
            if (isSafeLanding(candidate)) {
                return candidate;
            }
        }
        return candidates.isEmpty() ? new Location(world, x + 0.5D, y + 1.0D, z + 0.5D) : candidates.get(0);
    }

    private Location findPortalBuildBase(World world, int requestedX, int requestedY, int requestedZ, String axis) {
        int vertical = Math.max(8, configSupplier.get().portalResolveVerticalSearchBlocks);
        for (int dy = 0; dy <= vertical; dy++) {
            Location up = candidatePortalBase(world, requestedX, requestedY + dy, requestedZ, axis);
            if (up != null) return up;
            if (dy > 0) {
                Location down = candidatePortalBase(world, requestedX, requestedY - dy, requestedZ, axis);
                if (down != null) return down;
            }
        }
        return null;
    }

    private Location candidatePortalBase(World world, int x, int y, int z, String axis) {
        if (y < world.getMinHeight() + 1 || y + 4 >= world.getMaxHeight()) return null;
        if ("x".equals(axis)) {
            for (int dy = 0; dy <= 4; dy++) {
                for (int dx = 0; dx <= 3; dx++) {
                    Block block = world.getBlockAt(x + dx, y + dy, z);
                    boolean frame = dy == 0 || dy == 4 || dx == 0 || dx == 3;
                    if (!frame && !isReplaceable(block)) return null;
                    if (frame && !isReplaceable(block) && block.getType() != Material.OBSIDIAN) return null;
                }
            }
            return new Location(world, x, y, z);
        }
        for (int dy = 0; dy <= 4; dy++) {
            for (int dz = 0; dz <= 3; dz++) {
                Block block = world.getBlockAt(x, y + dy, z + dz);
                boolean frame = dy == 0 || dy == 4 || dz == 0 || dz == 3;
                if (!frame && !isReplaceable(block)) return null;
                if (frame && !isReplaceable(block) && block.getType() != Material.OBSIDIAN) return null;
            }
        }
        return new Location(world, x, y, z);
    }

    private Location safeLandingNearPortalBlock(Block portalBlock, int preferredNormalX, int preferredNormalZ, String sourcePortalAxis, float requestedYaw) {
        java.util.List<Block> candidates = new java.util.ArrayList<>();
        BlockFace preferred = preferredFaceForPortal(portalBlock, preferredNormalX, preferredNormalZ, sourcePortalAxis, requestedYaw);
        if (preferred != null) {
            candidates.add(portalBlock.getRelative(preferred));
            candidates.add(portalBlock.getRelative(preferred.getOppositeFace()));
        }
        addCandidate(candidates, portalBlock.getRelative(BlockFace.NORTH));
        addCandidate(candidates, portalBlock.getRelative(BlockFace.SOUTH));
        addCandidate(candidates, portalBlock.getRelative(BlockFace.EAST));
        addCandidate(candidates, portalBlock.getRelative(BlockFace.WEST));
        addCandidate(candidates, portalBlock);
        addCandidate(candidates, portalBlock.getRelative(BlockFace.DOWN));
        addCandidate(candidates, portalBlock.getRelative(BlockFace.UP));
        for (Block candidate : candidates) {
            Location landing = new Location(candidate.getWorld(), candidate.getX() + 0.5D, candidate.getY(), candidate.getZ() + 0.5D);
            if (isSafeLanding(landing)) {
                return landing;
            }
        }
        return new Location(portalBlock.getWorld(), portalBlock.getX() + 0.5D, portalBlock.getY(), portalBlock.getZ() + 0.5D);
    }

    private void addCandidate(java.util.List<Block> candidates, Block block) {
        for (Block existing : candidates) {
            if (existing.getX() == block.getX() && existing.getY() == block.getY() && existing.getZ() == block.getZ()) {
                return;
            }
        }
        candidates.add(block);
    }

    private BlockFace preferredFaceForPortal(Block portalBlock, int preferredNormalX, int preferredNormalZ, String sourcePortalAxis, float requestedYaw) {
        String targetAxis = portalAxis(portalBlock);
        String sourceAxis = normalizeAxis(sourcePortalAxis);

        // Same-axis portals can preserve the source side literally: +Z stays +Z for
        // X-axis portals, and +X stays +X for Z-axis portals. If the existing
        // destination portal has the opposite axis, use player/request yaw to pick
        // the compatible front/back side for that portal instead of falling back to
        // a fixed NORTH/SOUTH/EAST/WEST candidate order.
        if (targetAxis.equals("x")) {
            if ("x".equals(sourceAxis) && preferredNormalZ != 0) {
                return preferredNormalZ > 0 ? BlockFace.SOUTH : BlockFace.NORTH;
            }
            int zSign = yawZSign(requestedYaw);
            return zSign >= 0 ? BlockFace.SOUTH : BlockFace.NORTH;
        }
        if ("z".equals(sourceAxis) && preferredNormalX != 0) {
            return preferredNormalX > 0 ? BlockFace.EAST : BlockFace.WEST;
        }
        int xSign = yawXSign(requestedYaw);
        return xSign >= 0 ? BlockFace.EAST : BlockFace.WEST;
    }

    private String normalizeAxis(String axis) {
        if (axis == null) {
            return "";
        }
        String normalized = axis.trim().toLowerCase();
        return ("x".equals(normalized) || "z".equals(normalized)) ? normalized : "";
    }

    private int yawXSign(float yawDegrees) {
        double yaw = Math.toRadians(yawDegrees);
        double lookX = -Math.sin(yaw);
        if (Math.abs(lookX) < 0.001D) {
            return 1;
        }
        return lookX >= 0.0D ? 1 : -1;
    }

    private int yawZSign(float yawDegrees) {
        double yaw = Math.toRadians(yawDegrees);
        double lookZ = Math.cos(yaw);
        if (Math.abs(lookZ) < 0.001D) {
            return 1;
        }
        return lookZ >= 0.0D ? 1 : -1;
    }

    private Location findSafeLanding(World world, int x, int y, int z, int verticalRadius) {
        int radius = Math.max(8, verticalRadius);
        for (int dy = 0; dy <= radius; dy++) {
            Location up = candidateSafeLanding(world, x, y + dy, z);
            if (up != null) return up;
            if (dy > 0) {
                Location down = candidateSafeLanding(world, x, y - dy, z);
                if (down != null) return down;
            }
        }
        return null;
    }

    private Location candidateSafeLanding(World world, int x, int y, int z) {
        if (y < world.getMinHeight() + 1 || y + 1 >= world.getMaxHeight()) return null;
        Location landing = new Location(world, x + 0.5D, y, z + 0.5D);
        return isSafeLanding(landing) ? landing : null;
    }

    private boolean isSafeLanding(Location landing) {
        World world = landing.getWorld();
        if (world == null) return false;
        int x = landing.getBlockX();
        int y = landing.getBlockY();
        int z = landing.getBlockZ();
        if (y < world.getMinHeight() + 1 || y + 1 >= world.getMaxHeight()) return false;
        Block floor = world.getBlockAt(x, y - 1, z);
        Block feet = world.getBlockAt(x, y, z);
        Block head = world.getBlockAt(x, y + 1, z);
        return isStandingSurface(floor) && isPassableForPlayer(feet) && isPassableForPlayer(head);
    }

    private boolean isStandingSurface(Block block) {
        if (block == null) return false;
        Material type = block.getType();
        if (type.isAir()) return false;
        if (type == Material.LAVA || type == Material.FIRE || type == Material.SOUL_FIRE || type == Material.CACTUS) return false;
        return type.isSolid();
    }

    private boolean isPassableForPlayer(Block block) {
        if (block == null) return true;
        Material type = block.getType();
        return type.isAir()
                || block.isPassable()
                || type == Material.NETHER_PORTAL
                || type == Material.END_PORTAL;
    }

    private boolean isReplaceable(Block block) {
        if (block == null) return true;
        Material type = block.getType();
        return type.isAir()
                || block.isPassable()
                || type == Material.FIRE
                || type == Material.SOUL_FIRE
                || type == Material.TALL_GRASS
                || type == Material.SHORT_GRASS;
    }

    private PortalResolveResponse responseAt(String dimension,
                                             Location location,
                                             PortalResolveRequest request,
                                             boolean foundPortal,
                                             boolean createdPortal,
                                             String message,
                                             PortalSurface surface) {
        if (surface != null) {
            int[] normal = request.allowCreate()
                    ? portalNormalForLanding(surface, location)
                    : preferredPreviewNormalForSurface(surface, request, location);
            float landingYaw = yawForNormal(normal[0], normal[1], request.yaw());
            return PortalResolveResponse.okWithPortal(
                    dimension,
                    location.getX(),
                    location.getY(),
                    location.getZ(),
                    landingYaw,
                    request.pitch(),
                    foundPortal,
                    createdPortal,
                    message,
                    surface.axis(),
                    surface.minY(),
                    surface.maxY(),
                    surface.minLateral(),
                    surface.maxLateral(),
                    surface.centerX(),
                    surface.centerZ(),
                    normal[0],
                    normal[1]
            );
        }
        return PortalResolveResponse.ok(
                dimension,
                location.getX(),
                location.getY(),
                location.getZ(),
                request.yaw(),
                request.pitch(),
                foundPortal,
                createdPortal,
                message
        );
    }



    private int[] preferredPreviewNormalForSurface(PortalSurface surface, PortalResolveRequest request, Location landing) {
        if (surface == null || request == null) {
            return portalNormalForLanding(surface, landing);
        }
        String surfaceAxis = normalizeAxis(surface.axis());
        String sourceAxis = normalizeAxis(request.sourcePortalAxis());

        // Preview requests are non-mutating and should describe the requested
        // portal face, not necessarily the safe landing side. This lets the
        // gateway render different blocks for the front and back of the same
        // portal. Real transfers still use portalNormalForLanding so the player
        // lands/faces according to the actual safe side selected by Paper.
        if ("x".equals(surfaceAxis) && "x".equals(sourceAxis) && request.sourcePortalNormalZ() != 0) {
            return new int[] { 0, Integer.compare(request.sourcePortalNormalZ(), 0) };
        }
        if ("z".equals(surfaceAxis) && "z".equals(sourceAxis) && request.sourcePortalNormalX() != 0) {
            return new int[] { Integer.compare(request.sourcePortalNormalX(), 0), 0 };
        }
        return portalNormalForLanding(surface, landing);
    }

    private float yawForNormal(int normalX, int normalZ, float fallbackYaw) {
        if (normalX > 0) return -90.0F;
        if (normalX < 0) return 90.0F;
        if (normalZ > 0) return 0.0F;
        if (normalZ < 0) return 180.0F;
        return fallbackYaw;
    }

    private int[] portalNormalForLanding(PortalSurface surface, Location landing) {
        if (surface == null || landing == null) {
            return new int[] { 0, 0 };
        }
        if (surface.axis().equals("x")) {
            double planeZ = surface.centerZ() + 0.5D;
            return new int[] { 0, landing.getZ() >= planeZ ? 1 : -1 };
        }
        double planeX = surface.centerX() + 0.5D;
        return new int[] { landing.getX() >= planeX ? 1 : -1, 0 };
    }

    private PortalSurface collectNetherPortalSurface(Block seed) {
        if (seed == null || seed.getType() != Material.NETHER_PORTAL) {
            return null;
        }
        String axis = portalAxis(seed);
        int minY = seed.getY();
        int maxY = seed.getY();
        int minLateral = axis.equals("x") ? seed.getX() : seed.getZ();
        int maxLateral = minLateral;
        int fixedX = seed.getX();
        int fixedZ = seed.getZ();

        java.util.ArrayDeque<Block> queue = new java.util.ArrayDeque<>();
        java.util.HashSet<String> visited = new java.util.HashSet<>();
        queue.add(seed);
        visited.add(seed.getX() + ":" + seed.getY() + ":" + seed.getZ());

        while (!queue.isEmpty() && visited.size() < 128) {
            Block block = queue.poll();
            minY = Math.min(minY, block.getY());
            maxY = Math.max(maxY, block.getY());
            int lateral = axis.equals("x") ? block.getX() : block.getZ();
            minLateral = Math.min(minLateral, lateral);
            maxLateral = Math.max(maxLateral, lateral);
            if (axis.equals("x")) {
                fixedZ = block.getZ();
            } else {
                fixedX = block.getX();
            }

            Block[] neighbours = axis.equals("x")
                    ? new Block[] { block.getRelative(1, 0, 0), block.getRelative(-1, 0, 0), block.getRelative(0, 1, 0), block.getRelative(0, -1, 0) }
                    : new Block[] { block.getRelative(0, 0, 1), block.getRelative(0, 0, -1), block.getRelative(0, 1, 0), block.getRelative(0, -1, 0) };
            for (Block next : neighbours) {
                String key = next.getX() + ":" + next.getY() + ":" + next.getZ();
                if (visited.contains(key)) {
                    continue;
                }
                if (next.getType() == Material.NETHER_PORTAL && portalAxis(next).equals(axis)) {
                    visited.add(key);
                    queue.add(next);
                }
            }
        }

        int centerX = axis.equals("x") ? Math.floorDiv(minLateral + maxLateral, 2) : fixedX;
        int centerZ = axis.equals("z") ? Math.floorDiv(minLateral + maxLateral, 2) : fixedZ;
        return new PortalSurface(axis, minY, maxY, minLateral, maxLateral, centerX, centerZ);
    }

    private String portalAxis(Block block) {
        String data = block == null || block.getBlockData() == null ? "" : block.getBlockData().getAsString().toLowerCase(java.util.Locale.ROOT);
        return data.contains("axis=z") ? "z" : "x";
    }

    private int clampY(World world, int y) {
        return Math.max(world.getMinHeight() + 1, Math.min(world.getMaxHeight() - 2, y));
    }

    private static int floor(double value) {
        return (int) Math.floor(value);
    }

    private static double distanceSquared(double ax, double ay, double az, double bx, double by, double bz) {
        double dx = ax - bx;
        double dy = ay - by;
        double dz = az - bz;
        return dx * dx + dy * dy + dz * dz;
    }

    private void touchChunk(int chunkX, int chunkZ, String reason) {
        if (chunkToucher != null) {
            chunkToucher.touch(chunkX, chunkZ, reason);
        }
    }

    private void markDirty(int blockX, int blockZ) {
        if (dirtyMarker != null) {
            dirtyMarker.mark(Math.floorDiv(blockX, 16), Math.floorDiv(blockZ, 16));
        }
    }

    @FunctionalInterface
    public interface ChunkToucher {
        void touch(int chunkX, int chunkZ, String reason);
    }

    @FunctionalInterface
    public interface ChunkDirtyMarker {
        void mark(int chunkX, int chunkZ);
    }

    private record PortalSurface(String axis,
                                 int minY,
                                 int maxY,
                                 int minLateral,
                                 int maxLateral,
                                 int centerX,
                                 int centerZ) {}

    private record PortalSpot(Location landing, PortalSurface surface) {}
}

