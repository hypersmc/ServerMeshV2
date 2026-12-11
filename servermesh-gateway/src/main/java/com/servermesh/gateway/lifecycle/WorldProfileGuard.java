package com.servermesh.gateway.lifecycle;

import com.servermesh.common.node.MeshNodeStatus;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.common.world.WorldIdentity;
import com.servermesh.gateway.config.WorldProfileSettings;
import com.servermesh.gateway.node.PersistentNodeRegistry;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Fail-closed admission check for the observed loaded world on each shard.
 * Never mutates a world or silently accepts HTTP health in place of identity.
 *
 * Trust boundary: persistent STATUS is restricted to trusted mesh networks.
 * This check is not a cryptographic attestation of the remote Paper process.
 */
public final class WorldProfileGuard {
    public enum Status { DISABLED, UNVERIFIED, COMPATIBLE, MISMATCHED }

    public record Assessment(Status status, String reason) {
        public boolean compatible() {
            return status == Status.COMPATIBLE || status == Status.DISABLED;
        }
    }

    /** Compatibility API used by the existing health gate. */
    public record Verdict(boolean compatible, String reason) {}

    private final WorldProfileSettings profile;
    private final PersistentNodeRegistry registry;
    private final Map<String, WorldProfileSettings.Dimension> expected = new HashMap<>();
    private final Set<String> bootstrapShardIds;
    private final long heartbeatTimeoutMillis;

    public WorldProfileGuard(WorldProfileSettings profile, PersistentNodeRegistry registry,
                             String gatewayMinecraftVersion, List<ShardRoute> routes,
                             long heartbeatTimeoutMillis) {
        this.profile = Objects.requireNonNull(profile, "profile");
        this.registry = registry;
        this.heartbeatTimeoutMillis = Math.max(500L, heartbeatTimeoutMillis);
        this.bootstrapShardIds = profile.bootstrap != null && profile.bootstrap.enabled
                && profile.bootstrap.shardSecrets != null
                ? Set.copyOf(profile.bootstrap.shardSecrets.keySet()) : Set.of();
        if (!profile.enabled && bootstrapShardIds.isEmpty()) return;
        if (registry == null) throw new IllegalArgumentException("worldProfile requires persistent transport");
        if (blank(profile.profileId) || blank(profile.revision)) {
            throw new IllegalArgumentException("worldProfile requires profileId and revision");
        }
        if (blank(profile.minecraftVersion)) {
            throw new IllegalArgumentException("worldProfile.minecraftVersion must be configured explicitly");
        }
        if (!profile.minecraftVersion.equals(gatewayMinecraftVersion)) {
            throw new IllegalArgumentException("worldProfile Minecraft version " + profile.minecraftVersion
                    + " does not match Gateway Minestom Minecraft version " + gatewayMinecraftVersion);
        }
        if (profile.dimensions == null || profile.dimensions.isEmpty()) {
            throw new IllegalArgumentException("worldProfile.dimensions must define every routed dimension");
        }
        for (WorldProfileSettings.Dimension dimension : profile.dimensions) {
            if (dimension == null || blank(dimension.dimension) || dimension.seed == null || dimension.minY == null || dimension.maxY == null
                    || dimension.minY >= dimension.maxY || blank(dimension.environment) || blank(dimension.generator)
                    || dimension.enabledDatapacks == null) {
                throw new IllegalArgumentException("worldProfile dimension needs dimension, seed, minY, maxY, environment, generator and enabledDatapacks");
            }
            String key = MeshDimension.normalize(dimension.dimension);
            if (expected.putIfAbsent(key, dimension) != null) {
                throw new IllegalArgumentException("duplicate worldProfile dimension " + key);
            }
        }
        for (ShardRoute route : routes) {
            if (enforces(route) && !expected.containsKey(MeshDimension.normalize(route.dimension()))) {
                throw new IllegalArgumentException("worldProfile missing routed dimension " + route.dimension()
                        + " for shard " + route.shardId());
            }
        }
    }

    public boolean enabled() {
        return profile.enabled || !bootstrapShardIds.isEmpty();
    }

    /** Global admission or the individual shard named by an enabled bootstrap key. */
    public boolean enforces(ShardRoute shard) {
        return shard != null && (profile.enabled || bootstrapShardIds.contains(shard.shardId()));
    }

    public Verdict check(ShardRoute shard) {
        Assessment assessment = assess(shard);
        return new Verdict(assessment.compatible(), assessment.reason());
    }

    /** Detailed operator status without weakening the existing fail-closed gate. */
    public Assessment assess(ShardRoute shard) {
        if (shard == null) return unverified("missing shard");
        if (!enforces(shard)) return new Assessment(Status.DISABLED, "world profile enforcement disabled for shard");
        String shardId = shard.shardId();
        if (!registry.isFresh(shardId, heartbeatTimeoutMillis)) {
            return unverified("missing or stale persistent STATUS with world identity");
        }
        MeshNodeStatus status = registry.status(shardId).orElse(null);
        if (status == null || status.worldIdentity() == null) {
            return unverified("shard does not publish loaded-world identity (upgrade the Paper adapter)");
        }
        String routeDimension = MeshDimension.normalize(shard.dimension());
        if (!routeDimension.equals(MeshDimension.normalize(status.dimension()))) {
            return mismatched("reported shard dimension " + status.dimension() + " != route " + routeDimension);
        }
        WorldIdentity actual = status.worldIdentity();
        if (!routeDimension.equals(actual.dimension())) {
            return mismatched("loaded world dimension " + actual.dimension() + " != route " + routeDimension);
        }
        WorldProfileSettings.Dimension wanted = expected.get(routeDimension);
        if (wanted == null) return mismatched("unconfigured dimension " + routeDimension);
        if (!profile.minecraftVersion.equals(actual.minecraftVersion())) {
            return mismatched("Minecraft version expected=" + profile.minecraftVersion + " actual=" + actual.minecraftVersion());
        }
        if (wanted.seed.longValue() != actual.seed()) {
            return mismatched("world seed expected=" + wanted.seed + " actual=" + actual.seed());
        }
        if (wanted.minY.intValue() != actual.minY() || wanted.maxY.intValue() != actual.maxY()) {
            return mismatched("world build height expected=" + wanted.minY + ".." + wanted.maxY
                    + " actual=" + actual.minY() + ".." + actual.maxY());
        }
        if (!wanted.environment.equals(actual.environment())) {
            return mismatched("world environment expected=" + wanted.environment + " actual=" + actual.environment());
        }
        if (!wanted.generator.equals(actual.generator())) {
            return mismatched("chunk generator expected=" + wanted.generator + " actual=" + actual.generator());
        }
        List<String> packs = wanted.enabledDatapacks.stream().sorted().distinct().toList();
        if (!packs.equals(actual.enabledDatapacks())) {
            return mismatched("enabled datapack set expected=" + packs + " actual=" + actual.enabledDatapacks());
        }
        return new Assessment(Status.COMPATIBLE, "compatible");
    }

    private static Assessment unverified(String reason) {
        return new Assessment(Status.UNVERIFIED, reason);
    }

    private static Assessment mismatched(String reason) {
        return new Assessment(Status.MISMATCHED, reason);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
