package com.servermesh.gateway.lifecycle;

import com.servermesh.common.node.MeshNodeStatus;
import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.WorldIdentity;
import com.servermesh.gateway.config.WorldProfileSettings;
import com.servermesh.gateway.node.PersistentNodeRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorldProfileGuardTest {
    private static final ShardRoute EAST = new ShardRoute("east", "http://127.0.0.1:1",
            new RegionBounds(0, 100, -100, 100));

    private static WorldProfileSettings profile() {
        WorldProfileSettings config = new WorldProfileSettings();
        config.enabled = true;
        config.profileId = "world";
        config.revision = "r1";
        config.minecraftVersion = "1.21.7";
        WorldProfileSettings.Dimension dim = new WorldProfileSettings.Dimension();
        dim.dimension = "minecraft:overworld";
        dim.seed = -123456789L;
        dim.minY = -64;
        dim.maxY = 320;
        dim.environment = "NORMAL";
        dim.generator = "vanilla";
        dim.enabledDatapacks = List.of("vanilla", "file/custom-worldgen");
        config.dimensions = List.of(dim);
        return config;
    }

    private static WorldIdentity identity(String version, long seed, String environment,
                                          String generator, List<String> packs) {
        return new WorldIdentity(version, "minecraft:overworld", environment,
                seed, -64, 320, generator, packs);
    }

    private static WorldIdentity correct() {
        return identity("1.21.7", -123456789L, "NORMAL", "vanilla",
                List.of("file/custom-worldgen", "vanilla"));
    }

    private static void status(PersistentNodeRegistry registry, WorldIdentity identity) {
        registry.update(new MeshNodeStatus("east", "minecraft:overworld", "paper-adapter", "now",
                0, 0, 0, 0, 0, 0, 0, 0L, 0L, 0L,
                List.of(), List.of(), List.of(), List.of(), identity));
    }

    private static WorldProfileGuard guard(WorldProfileSettings config,
                                           PersistentNodeRegistry registry) {
        return new WorldProfileGuard(config, registry, "1.21.7", List.of(EAST), 3000L);
    }

    @Test
    void matchingRealWorldIdentityIsAcceptedRegardlessOfDatapackOrdering() {
        PersistentNodeRegistry registry = new PersistentNodeRegistry();
        status(registry, correct());
        assertTrue(guard(profile(), registry).check(EAST).compatible());
    }

    @Test
    void missingOrOldNodeIdentityFailsClosedEvenWithAHealthyStatus() {
        PersistentNodeRegistry registry = new PersistentNodeRegistry();
        WorldProfileGuard guard = guard(profile(), registry);
        assertFalse(guard.check(EAST).compatible());
        status(registry, null);
        assertTrue(guard.check(EAST).reason().contains("does not publish"));
        status(registry, correct());
        registry.markDisconnected("east");
        assertFalse(guard.check(EAST).compatible(), "disconnected STATUS cannot admit a shard");
    }

    @Test
    void everyObservedWorldMismatchIsRejected() {
        PersistentNodeRegistry registry = new PersistentNodeRegistry();
        WorldProfileGuard guard = guard(profile(), registry);
        List<WorldIdentity> wrong = List.of(
                identity("1.21.8", -123456789L, "NORMAL", "vanilla", List.of("vanilla", "file/custom-worldgen")),
                identity("1.21.7", -123456788L, "NORMAL", "vanilla", List.of("vanilla", "file/custom-worldgen")),
                identity("1.21.7", -123456789L, "NETHER", "vanilla", List.of("vanilla", "file/custom-worldgen")),
                identity("1.21.7", -123456789L, "NORMAL", "my.generator.Plugin", List.of("vanilla", "file/custom-worldgen")),
                identity("1.21.7", -123456789L, "NORMAL", "vanilla", List.of("vanilla"))
        );
        for (WorldIdentity actual : wrong) {
            status(registry, actual);
            assertFalse(guard.check(EAST).compatible(), "must reject " + actual);
        }
    }

    @Test
    void rejectsMisconfiguredProfilesBeforeListening() {
        WorldProfileSettings missingSeed = profile();
        missingSeed.dimensions.get(0).seed = null;
        assertThrows(IllegalArgumentException.class,
                () -> guard(missingSeed, new PersistentNodeRegistry()));

        WorldProfileSettings versionMismatch = profile();
        versionMismatch.minecraftVersion = "1.21.8";
        assertThrows(IllegalArgumentException.class,
                () -> guard(versionMismatch, new PersistentNodeRegistry()));

        WorldProfileSettings missingDimensions = profile();
        missingDimensions.dimensions = List.of();
        assertThrows(IllegalArgumentException.class,
                () -> guard(missingDimensions, new PersistentNodeRegistry()));
    }

    @Test
    void reportsUnverifiedMismatchedCompatibleAndDisabledSeparately() {
        PersistentNodeRegistry registry = new PersistentNodeRegistry();
        WorldProfileGuard enabled = guard(profile(), registry);
        assertEquals(WorldProfileGuard.Status.UNVERIFIED, enabled.assess(EAST).status());
        status(registry, identity("1.21.7", 111L, "NORMAL", "vanilla", List.of("vanilla")));
        assertEquals(WorldProfileGuard.Status.MISMATCHED, enabled.assess(EAST).status());
        status(registry, correct());
        assertEquals(WorldProfileGuard.Status.COMPATIBLE, enabled.assess(EAST).status());
        registry.markDisconnected("east");
        assertEquals(WorldProfileGuard.Status.UNVERIFIED, enabled.assess(EAST).status());
        assertEquals(WorldProfileGuard.Status.DISABLED,
                guard(new WorldProfileSettings(), registry).assess(EAST).status());
    }

    @Test
    void bootstrapShardAloneIsGatedWhileExistingUnenrolledShardRemainsAvailable() {
        WorldProfileSettings settings = profile();
        settings.enabled = false;
        settings.bootstrap.enabled = true;
        settings.bootstrap.shardSecrets.put("east",
                "2e7ad95f198a4f29a7b5019f3cc8bda8c722ce064cb36db135dcb61c892dcc78");
        ShardRoute west = new ShardRoute("west", "http://127.0.0.1:2",
                new RegionBounds(-100, -1, -100, 100));
        PersistentNodeRegistry registry = new PersistentNodeRegistry();
        WorldProfileGuard scoped = new WorldProfileGuard(settings, registry,
                "1.21.7", List.of(EAST, west), 3000L);

        assertTrue(scoped.enabled());
        assertTrue(scoped.enforces(EAST));
        assertFalse(scoped.enforces(west));
        assertEquals(WorldProfileGuard.Status.UNVERIFIED, scoped.assess(EAST).status());
        assertEquals(WorldProfileGuard.Status.DISABLED, scoped.assess(west).status());
        assertTrue(scoped.check(west).compatible());
        status(registry, correct());
        assertEquals(WorldProfileGuard.Status.COMPATIBLE, scoped.assess(EAST).status());
        status(registry, identity("1.21.7", 101L, "NORMAL", "vanilla", List.of("vanilla")));
        assertEquals(WorldProfileGuard.Status.MISMATCHED, scoped.assess(EAST).status());
        assertFalse(scoped.check(EAST).compatible());
    }

    @Test
    void disabledModePreservesLegacyHttpAndDemoCompatibility() {
        WorldProfileSettings settings = new WorldProfileSettings();
        PersistentNodeRegistry registry = new PersistentNodeRegistry();
        assertTrue(guard(settings, registry).check(EAST).compatible());
    }
}
