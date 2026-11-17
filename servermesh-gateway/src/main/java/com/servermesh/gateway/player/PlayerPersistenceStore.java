package com.servermesh.gateway.player;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.servermesh.common.player.PlayerPose;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.gateway.config.GatewayConfig;

import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** File-backed gateway player persistence for restart-safe last known locations. */
public final class PlayerPersistenceStore {
    private final ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final GatewayConfig config;
    private final Path path;
    private final Map<UUID, PersistedPlayerState> states = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastSavedMillis = new ConcurrentHashMap<>();
    private volatile long lastLoadedFileMillis = -1L;

    public PlayerPersistenceStore(GatewayConfig config) {
        this.config = config;
        this.path = Path.of(config.playerLocationPersistenceFile == null || config.playerLocationPersistenceFile.isBlank()
                ? "servermesh-player-locations.json"
                : config.playerLocationPersistenceFile);
        load();
    }

    public Optional<PersistedPlayerState> load(UUID playerId) {
        if (!config.playerLocationPersistenceEnabled || playerId == null) {
            return Optional.empty();
        }
        reloadIfFileChanged();
        return Optional.ofNullable(states.get(playerId));
    }

    public String describe(UUID playerId) {
        PersistedPlayerState state = load(playerId).orElse(null);
        if (state == null || state.pose == null) {
            return "none";
        }
        return "dimension=" + MeshDimension.normalize(state.dimension)
                + " pos=" + String.format("%.2f %.2f %.2f", state.pose.x(), state.pose.y(), state.pose.z())
                + " authority=" + (state.authorityShardId == null ? "" : state.authorityShardId)
                + " reason=" + (state.reason == null ? "" : state.reason)
                + " savedAt=" + state.savedAtMillis;
    }

    public void saveNow(Player player, String authorityShardId, String reason) {
        saveNow(player, authorityShardId, config.defaultDimension, reason);
    }

    public void saveNow(Player player, String authorityShardId, String dimension, String reason) {
        if (!config.playerLocationPersistenceEnabled || player == null) {
            return;
        }
        save(player, player.getPosition(), authorityShardId, dimension, reason, true);
    }

    /** Saves an explicit accepted position instead of reading a potentially temporary client position. */
    public void saveNowAt(Player player, Pos acceptedPosition, String authorityShardId, String dimension, String reason) {
        if (!config.playerLocationPersistenceEnabled || player == null || acceptedPosition == null) {
            return;
        }
        save(player, acceptedPosition, authorityShardId, dimension, reason, true);
    }

    public void saveEventually(Player player, String authorityShardId, String reason) {
        saveEventually(player, authorityShardId, config.defaultDimension, reason);
    }

    public void saveEventually(Player player, String authorityShardId, String dimension, String reason) {
        if (!config.playerLocationPersistenceEnabled || player == null) {
            return;
        }
        save(player, player.getPosition(), authorityShardId, dimension, reason, false);
    }

    public void saveEventuallyAt(Player player, Pos acceptedPosition, String authorityShardId, String dimension, String reason) {
        if (!config.playerLocationPersistenceEnabled || player == null || acceptedPosition == null) {
            return;
        }
        save(player, acceptedPosition, authorityShardId, dimension, reason, false);
    }

    private synchronized void save(Player player, Pos acceptedPosition, String authorityShardId, String dimension, String reason, boolean force) {
        long now = System.currentTimeMillis();
        long interval = Math.max(250L, config.playerLocationSaveIntervalMillis);
        UUID playerId = player.getUuid();
        if (!force && now - lastSavedMillis.getOrDefault(playerId, 0L) < interval) {
            return;
        }
        Pos pos = acceptedPosition;
        PersistedPlayerState previous = states.get(playerId);
        PersistedPlayerState state = new PersistedPlayerState(
                playerId.toString(),
                player.getUsername(),
                MeshDimension.normalize(dimension),
                new PlayerPose(pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch()),
                authorityShardId == null ? "" : authorityShardId,
                Math.max(0.0D, (double) player.getHealth()),
                player.getFood(),
                GatewayPlayerSnapshots.gameModeKey(player),
                GatewayPlayerSnapshots.shouldAllowFlying(GatewayPlayerSnapshots.gameModeKey(player), player),
                previous != null && previous.forceGameMode,
                previous != null && previous.hasBedRespawn,
                previous == null ? 0 : previous.bedBlockX,
                previous == null ? 0 : previous.bedBlockY,
                previous == null ? 0 : previous.bedBlockZ,
                previous == null ? null : previous.bedRespawnPose,
                now,
                reason == null ? "" : reason
        );
        states.put(playerId, state);
        lastSavedMillis.put(playerId, now);
        flush();
    }


    public synchronized void saveBedRespawn(Player player, String authorityShardId, int bedBlockX, int bedBlockY, int bedBlockZ, Pos respawnPos, String reason) {
        saveBedRespawn(player, authorityShardId, config.defaultDimension, bedBlockX, bedBlockY, bedBlockZ, respawnPos, reason);
    }

    public synchronized void saveBedRespawn(Player player, String authorityShardId, String dimension, int bedBlockX, int bedBlockY, int bedBlockZ, Pos respawnPos, String reason) {
        if (!config.playerLocationPersistenceEnabled || player == null || respawnPos == null) {
            return;
        }
        long now = System.currentTimeMillis();
        UUID playerId = player.getUuid();
        Pos current = player.getPosition();
        PersistedPlayerState previous = states.get(playerId);
        PersistedPlayerState state = new PersistedPlayerState(
                playerId.toString(),
                player.getUsername(),
                MeshDimension.normalize(dimension),
                new PlayerPose(current.x(), current.y(), current.z(), current.yaw(), current.pitch()),
                authorityShardId == null ? "" : authorityShardId,
                Math.max(0.0D, (double) player.getHealth()),
                player.getFood(),
                GatewayPlayerSnapshots.gameModeKey(player),
                GatewayPlayerSnapshots.shouldAllowFlying(GatewayPlayerSnapshots.gameModeKey(player), player),
                previous != null && previous.forceGameMode,
                true,
                bedBlockX,
                bedBlockY,
                bedBlockZ,
                new PlayerPose(respawnPos.x(), respawnPos.y(), respawnPos.z(), respawnPos.yaw(), respawnPos.pitch()),
                now,
                reason == null ? "" : reason
        );
        states.put(playerId, state);
        lastSavedMillis.put(playerId, now);
        flush();
    }

    public synchronized void clearBedRespawn(UUID playerId, String reason) {
        if (!config.playerLocationPersistenceEnabled || playerId == null) {
            return;
        }
        PersistedPlayerState previous = states.get(playerId);
        if (previous == null || !previous.hasBedRespawn) {
            return;
        }
        PersistedPlayerState cleared = new PersistedPlayerState(
                previous.playerId,
                previous.username,
                MeshDimension.normalize(previous.dimension),
                previous.pose,
                previous.authorityShardId,
                previous.health,
                previous.food,
                previous.gameMode,
                previous.allowFlying,
                previous.forceGameMode,
                false,
                0,
                0,
                0,
                null,
                System.currentTimeMillis(),
                reason == null ? "bed-cleared" : reason
        );
        states.put(playerId, cleared);
        flush();
    }

    private synchronized void load() {
        if (!Files.exists(path)) {
            return;
        }
        try {
            PersistedPlayerStateFile file = mapper.readValue(path.toFile(), PersistedPlayerStateFile.class);
            if (file.players != null) {
                for (PersistedPlayerState state : file.players.values()) {
                    if (state == null || state.playerId == null || state.playerId.isBlank()) continue;
                    try {
                        state.dimension = MeshDimension.normalize(state.dimension == null || state.dimension.isBlank() ? config.defaultDimension : state.dimension);
                        states.put(UUID.fromString(state.playerId), state);
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        } catch (Exception e) {
            System.err.printf("[gateway] failed to read player location persistence file %s: %s%n", path.toAbsolutePath(), e.getMessage());
        } finally {
            rememberLoadedFileTimestamp();
        }
    }

    private synchronized void flush() {
        try {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, PersistedPlayerState> ordered = new LinkedHashMap<>();
            states.entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> ordered.put(entry.getKey().toString(), entry.getValue()));
            PersistedPlayerStateFile file = new PersistedPlayerStateFile(1, System.currentTimeMillis(), ordered);
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            mapper.writeValue(tmp.toFile(), file);
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            rememberLoadedFileTimestamp();
        } catch (IOException atomicMoveFailed) {
            try {
                Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
                rememberLoadedFileTimestamp();
            } catch (Exception e) {
                System.err.printf("[gateway] failed to write player location persistence file %s: %s%n", path.toAbsolutePath(), e.getMessage());
            }
        } catch (Exception e) {
            System.err.printf("[gateway] failed to write player location persistence file %s: %s%n", path.toAbsolutePath(), e.getMessage());
        }
    }


    private synchronized void reloadIfFileChanged() {
        if (!Files.exists(path)) {
            if (lastLoadedFileMillis != -1L) {
                states.clear();
                lastLoadedFileMillis = -1L;
            }
            return;
        }
        long fileMillis = fileMillis(path);
        if (fileMillis == lastLoadedFileMillis) {
            return;
        }
        states.clear();
        load();
    }

    private void rememberLoadedFileTimestamp() {
        lastLoadedFileMillis = Files.exists(path) ? fileMillis(path) : -1L;
    }

    private static long fileMillis(Path path) {
        try {
            FileTime time = Files.getLastModifiedTime(path);
            return time == null ? -1L : time.toMillis();
        } catch (Exception ignored) {
            return -1L;
        }
    }

    public static Pos toPos(PersistedPlayerState state) {
        PlayerPose pose = state == null ? null : state.pose;
        if (pose == null) {
            return null;
        }
        return new Pos(pose.x(), pose.y(), pose.z(), pose.yaw(), pose.pitch());
    }

    public static final class PersistedPlayerStateFile {
        public int version;
        public long savedAtMillis;
        public Map<String, PersistedPlayerState> players;

        public PersistedPlayerStateFile() {
        }

        public PersistedPlayerStateFile(int version, long savedAtMillis, Map<String, PersistedPlayerState> players) {
            this.version = version;
            this.savedAtMillis = savedAtMillis;
            this.players = players;
        }
    }

    public static final class PersistedPlayerState {
        public String playerId;
        public String username;
        public String dimension;
        public PlayerPose pose;
        public String authorityShardId;
        public double health;
        public int food;
        public String gameMode;
        public boolean allowFlying;
        /** If true, this file intentionally overrides defaultGameMode for this player. */
        public boolean forceGameMode;
        /** True when the player has a bed-backed respawn point separate from restart location. */
        public boolean hasBedRespawn;
        public int bedBlockX;
        public int bedBlockY;
        public int bedBlockZ;
        public PlayerPose bedRespawnPose;
        public long savedAtMillis;
        public String reason;

        public PersistedPlayerState() {
        }

        public PersistedPlayerState(String playerId,
                                    String username,
                                    String dimension,
                                    PlayerPose pose,
                                    String authorityShardId,
                                    double health,
                                    int food,
                                    String gameMode,
                                    boolean allowFlying,
                                    boolean forceGameMode,
                                    boolean hasBedRespawn,
                                    int bedBlockX,
                                    int bedBlockY,
                                    int bedBlockZ,
                                    PlayerPose bedRespawnPose,
                                    long savedAtMillis,
                                    String reason) {
            this.playerId = playerId;
            this.username = username;
            this.dimension = MeshDimension.normalize(dimension);
            this.pose = pose;
            this.authorityShardId = authorityShardId;
            this.health = health;
            this.food = food;
            this.gameMode = gameMode;
            this.allowFlying = allowFlying;
            this.forceGameMode = forceGameMode;
            this.hasBedRespawn = hasBedRespawn;
            this.bedBlockX = bedBlockX;
            this.bedBlockY = bedBlockY;
            this.bedBlockZ = bedBlockZ;
            this.bedRespawnPose = bedRespawnPose;
            this.savedAtMillis = savedAtMillis;
            this.reason = reason;
        }
    }
}
