package com.servermesh.gateway.player;

import com.servermesh.common.world.MeshDimension;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;

import net.kyori.adventure.text.Component;
import net.minestom.server.coordinate.BlockVec;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.Block.Getter.Condition;
import net.minestom.server.instance.block.BlockFace;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Resolves ServerMesh respawn positions independently from restart-location persistence.
 *
 * Last-location persistence is for reconnect/restart continuity. Death respawn must follow
 * vanilla player semantics instead: use the player's bed if it still exists and has a safe
 * nearby spawn position, otherwise fall back to the configured world spawn.
 */
public final class PlayerRespawnResolver {
    private final GatewayConfig config;
    private final InstanceContainer instance;
    private final PlayerPersistenceStore persistenceStore;
    private final RegionDirectory directory;
    private final ShardHealthMonitor healthMonitor;

    public PlayerRespawnResolver(GatewayConfig config,
                                 InstanceContainer instance,
                                 PlayerPersistenceStore persistenceStore,
                                 RegionDirectory directory,
                                 ShardHealthMonitor healthMonitor) {
        this.config = Objects.requireNonNull(config, "config");
        this.instance = Objects.requireNonNull(instance, "instance");
        this.persistenceStore = Objects.requireNonNull(persistenceStore, "persistenceStore");
        this.directory = Objects.requireNonNull(directory, "directory");
        this.healthMonitor = Objects.requireNonNull(healthMonitor, "healthMonitor");
    }

    public boolean handleBedUse(Player player, String dimension, BlockVec clickedPosition, Block clickedBlock, String authorityShardId) {
        dimension = MeshDimension.normalize(dimension);
        if (!config.playerBedRespawnEnabled || player == null || clickedPosition == null || !isBed(clickedBlock)) {
            return false;
        }
        if (!isBedUsableShard(dimension, clickedPosition)) {
            player.sendActionBar(Component.text("ServerMesh bed spawn not set: bed shard is unavailable"));
            return true;
        }
        BlockVec foot = bedFootPosition(clickedPosition, clickedBlock);
        Optional<Pos> spawn = safeRespawnAroundBed(foot);
        if (spawn.isEmpty()) {
            player.sendActionBar(Component.text("ServerMesh bed spawn not set: bed is obstructed"));
            return true;
        }
        Pos safe = spawn.get();
        Pos respawn = new Pos(safe.x(), safe.y(), safe.z(), player.getPosition().yaw(), player.getPosition().pitch());
        player.setRespawnPoint(respawn);
        persistenceStore.saveBedRespawn(player, authorityShardId, dimension, foot.blockX(), foot.blockY(), foot.blockZ(), respawn, "bed-use");
        player.sendMessage(Component.text("ServerMesh respawn point set at bed"));
        return true;
    }

    public Pos resolveRespawnPosition(Player player) {
        Pos fallback = configuredSpawn();
        if (!config.playerBedRespawnEnabled || player == null) {
            return fallback;
        }
        Optional<PlayerPersistenceStore.PersistedPlayerState> state = persistenceStore.load(player.getUuid());
        if (state.isEmpty() || !state.get().hasBedRespawn) {
            return fallback;
        }
        PlayerPersistenceStore.PersistedPlayerState persisted = state.get();
        BlockVec bedFoot = new BlockVec(persisted.bedBlockX, persisted.bedBlockY, persisted.bedBlockZ);
        String dimension = MeshDimension.normalize(persisted.dimension);
        if (!isBedUsableShard(dimension, bedFoot)) {
            player.sendMessage(Component.text("ServerMesh respawn point unavailable: bed shard is offline; using spawn"));
            return fallback;
        }
        if (config.forceLoadBedChunkForRespawn) {
            try {
                instance.loadChunk(Math.floorDiv(bedFoot.blockX(), 16), Math.floorDiv(bedFoot.blockZ(), 16)).join();
            } catch (Throwable e) {
                player.sendMessage(Component.text("ServerMesh respawn point unavailable: could not load bed chunk; using spawn"));
                return fallback;
            }
        }
        Block bedBlock = blockAt(bedFoot.blockX(), bedFoot.blockY(), bedFoot.blockZ());
        if (!isBed(bedBlock)) {
            persistenceStore.clearBedRespawn(player.getUuid(), "bed-missing");
            player.sendMessage(Component.text("Your home bed was missing; using ServerMesh spawn"));
            return fallback;
        }
        BlockVec foot = bedFootPosition(bedFoot, bedBlock);
        Optional<Pos> safe = safeRespawnAroundBed(foot);
        if (safe.isEmpty()) {
            player.sendMessage(Component.text("Your home bed was obstructed; using ServerMesh spawn"));
            return fallback;
        }
        Pos respawn = safe.get();
        float yaw = persisted.bedRespawnPose == null ? fallback.yaw() : persisted.bedRespawnPose.yaw();
        float pitch = persisted.bedRespawnPose == null ? fallback.pitch() : persisted.bedRespawnPose.pitch();
        return new Pos(respawn.x(), respawn.y(), respawn.z(), yaw, pitch);
    }

    public Pos configuredSpawn() {
        return new Pos(config.spawnX, config.spawnY, config.spawnZ, config.spawnYaw, config.spawnPitch);
    }

    private boolean isBedUsableShard(String dimension, BlockVec position) {
        if (position == null) return false;
        try {
            String shardId = directory.ownerForBlock(MeshDimension.normalize(dimension), position.blockX(), position.blockZ()).shardId();
            return !healthMonitor.isUnavailable(shardId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private Optional<Pos> safeRespawnAroundBed(BlockVec bedFoot) {
        if (bedFoot == null) return Optional.empty();
        Block footBlock = blockAt(bedFoot.blockX(), bedFoot.blockY(), bedFoot.blockZ());
        if (!isBed(footBlock)) return Optional.empty();
        BlockFace facing = bedFacing(footBlock);
        BlockVec head = relative(bedFoot, facing);
        Block headBlock = blockAt(head.blockX(), head.blockY(), head.blockZ());
        if (!isBed(headBlock)) return Optional.empty();

        List<BlockVec> candidates = bedRespawnCandidates(bedFoot, head, facing);
        return candidates.stream()
                .filter(this::isSafeRespawnFeetBlock)
                .min(Comparator.comparingDouble(candidate -> distanceSquared(candidate, bedFoot)))
                .map(candidate -> new Pos(candidate.blockX() + 0.5D, candidate.blockY(), candidate.blockZ() + 0.5D, 0.0F, 0.0F));
    }

    private List<BlockVec> bedRespawnCandidates(BlockVec foot, BlockVec head, BlockFace facing) {
        List<BlockVec> candidates = new ArrayList<>();
        BlockFace left = rotateLeft(facing);
        BlockFace right = rotateRight(facing);
        addCandidate(candidates, relative(foot, left));
        addCandidate(candidates, relative(head, left));
        addCandidate(candidates, relative(foot, right));
        addCandidate(candidates, relative(head, right));
        addCandidate(candidates, relative(foot, opposite(facing)));
        addCandidate(candidates, relative(head, facing));
        // Vanilla can sometimes place the player one block above nearby terrain around beds.
        int initialSize = candidates.size();
        for (int i = 0; i < initialSize; i++) {
            BlockVec base = candidates.get(i);
            addCandidate(candidates, new BlockVec(base.blockX(), base.blockY() + 1, base.blockZ()));
        }
        return candidates;
    }

    private static void addCandidate(List<BlockVec> candidates, BlockVec candidate) {
        for (BlockVec existing : candidates) {
            if (existing.blockX() == candidate.blockX() && existing.blockY() == candidate.blockY() && existing.blockZ() == candidate.blockZ()) {
                return;
            }
        }
        candidates.add(candidate);
    }

    private boolean isSafeRespawnFeetBlock(BlockVec feet) {
        Block feetBlock = blockAt(feet.blockX(), feet.blockY(), feet.blockZ());
        Block headBlock = blockAt(feet.blockX(), feet.blockY() + 1, feet.blockZ());
        Block floorBlock = blockAt(feet.blockX(), feet.blockY() - 1, feet.blockZ());
        return isPassableForRespawn(feetBlock)
                && isPassableForRespawn(headBlock)
                && isStandingSurface(floorBlock);
    }

    private boolean isPassableForRespawn(Block block) {
        if (block == null || block.isAir()) return true;
        String key = block.key().asString().toLowerCase(Locale.ROOT);
        return key.equals("minecraft:water")
                || key.equals("minecraft:grass")
                || key.equals("minecraft:tall_grass")
                || key.equals("minecraft:fern")
                || key.equals("minecraft:large_fern")
                || key.equals("minecraft:snow")
                || key.equals("minecraft:vine")
                || key.equals("minecraft:glow_lichen");
    }

    private boolean isStandingSurface(Block block) {
        if (block == null || block.isAir()) return false;
        if (isPassableForRespawn(block)) return false;
        String key = block.key().asString().toLowerCase(Locale.ROOT);
        try {
            return block.isSolid();
        } catch (Throwable ignored) {
            return !key.contains("air");
        }
    }

    private BlockVec bedFootPosition(BlockVec clickedPosition, Block block) {
        if (clickedPosition == null || !isBed(block)) return clickedPosition;
        String part = property(block, "part");
        BlockFace facing = bedFacing(block);
        if ("head".equals(part)) {
            return relative(clickedPosition, opposite(facing));
        }
        return clickedPosition;
    }

    private BlockFace bedFacing(Block block) {
        String facing = property(block, "facing");
        return switch (facing) {
            case "east" -> BlockFace.EAST;
            case "south" -> BlockFace.SOUTH;
            case "west" -> BlockFace.WEST;
            default -> BlockFace.NORTH;
        };
    }

    private static BlockFace opposite(BlockFace face) {
        return switch (face) {
            case NORTH -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.NORTH;
            case EAST -> BlockFace.WEST;
            case WEST -> BlockFace.EAST;
            default -> BlockFace.NORTH;
        };
    }

    private static BlockFace rotateLeft(BlockFace face) {
        return switch (face) {
            case NORTH -> BlockFace.WEST;
            case WEST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.EAST;
            case EAST -> BlockFace.NORTH;
            default -> BlockFace.WEST;
        };
    }

    private static BlockFace rotateRight(BlockFace face) {
        return switch (face) {
            case NORTH -> BlockFace.EAST;
            case EAST -> BlockFace.SOUTH;
            case SOUTH -> BlockFace.WEST;
            case WEST -> BlockFace.NORTH;
            default -> BlockFace.EAST;
        };
    }

    private static BlockVec relative(BlockVec origin, BlockFace face) {
        return switch (face) {
            case NORTH -> new BlockVec(origin.blockX(), origin.blockY(), origin.blockZ() - 1);
            case SOUTH -> new BlockVec(origin.blockX(), origin.blockY(), origin.blockZ() + 1);
            case EAST -> new BlockVec(origin.blockX() + 1, origin.blockY(), origin.blockZ());
            case WEST -> new BlockVec(origin.blockX() - 1, origin.blockY(), origin.blockZ());
            default -> origin;
        };
    }

    private static double distanceSquared(BlockVec a, BlockVec b) {
        double dx = a.blockX() - b.blockX();
        double dy = a.blockY() - b.blockY();
        double dz = a.blockZ() - b.blockZ();
        return dx * dx + dy * dy + dz * dz;
    }

    private boolean isBed(Block block) {
        return block != null && !block.isAir() && block.key() != null
                && block.key().asString().toLowerCase(Locale.ROOT).endsWith("_bed");
    }

    private static String property(Block block, String key) {
        try {
            String value = block.getProperty(key);
            return value == null ? "" : value.toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private Block blockAt(int x, int y, int z) {
        try {
            return instance.getBlock(x, y, z, Condition.NONE);
        } catch (Throwable ignored) {
            return Block.AIR;
        }
    }
}
