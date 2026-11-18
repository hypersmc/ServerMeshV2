package com.servermesh.gateway.provision;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.config.WorldProfileSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PaperShardProvisionerTest {
    @TempDir Path root;

    private record Fixture(Path gateway, Path paperDir, Path paperConfig, Path properties) {}

    private Fixture fixture() throws Exception {
        GatewayConfig gateway = new GatewayConfig();
        gateway.worldProfile.enabled = false; // Preparation is allowed before enforcing.
        gateway.worldProfile.profileId = "one-logical-world";
        gateway.worldProfile.revision = "r2";
        gateway.worldProfile.minecraftVersion = "1.21.7";
        WorldProfileSettings.Dimension expected = new WorldProfileSettings.Dimension();
        expected.dimension = MeshDimension.OVERWORLD;
        expected.seed = -7668965702420534725L;
        expected.environment = "NORMAL";
        expected.minY = -64;
        expected.maxY = 320;
        expected.generator = "vanilla";
        expected.enabledDatapacks = List.of("paper", "file/bukkit", "vanilla");
        gateway.worldProfile.dimensions = List.of(expected);

        Path gatewayFile = root.resolve("gateway.json");
        new ObjectMapper().writeValue(gatewayFile.toFile(), gateway);
        Path paperDir = Files.createDirectory(root.resolve("paper"));
        Path configDir = Files.createDirectories(paperDir.resolve("plugins/ServerMeshPaperAdapter"));
        Path paperConfig = configDir.resolve("config.yml");
        Files.writeString(paperConfig, """
                # deliberately use a shard that matches Gateway's default route
                shardId: west
                dimension: minecraft:overworld
                world: world
                bounds:
                  maxX: -1
                """);
        Path props = paperDir.resolve("server.properties");
        Files.writeString(props, """
                # Operator customized setting must survive exactly.
                online-mode=false
                level-name=world
                level-seed=
                level-type=minecraft:normal
                generate-structures=true
                generator-settings={}
                initial-enabled-packs=vanilla
                initial-disabled-packs=
                server-port=25701
                motd=Operator Paper West
                """);
        return new Fixture(gatewayFile, paperDir, paperConfig, props);
    }

    private PaperShardProvisioner.Plan inspect(Fixture f) throws Exception {
        return PaperShardProvisioner.inspect(f.gateway(), f.paperDir(), f.paperConfig());
    }

    @Test
    void dryRunDoesNotTouchAnyFileAndMatchesActualRoute() throws Exception {
        Fixture f = fixture();
        String original = Files.readString(f.properties());
        PaperShardProvisioner.Plan plan = inspect(f);
        assertEquals("west", plan.shardId());
        assertEquals("world", plan.worldName());
        assertEquals("1.21.7", plan.minecraftVersion());
        assertEquals(-7668965702420534725L, plan.seed());
        assertFalse(plan.profileEnforced());
        assertEquals(original, Files.readString(f.properties()));
        assertFalse(Files.exists(plan.manifest()));
        assertFalse(Files.exists(f.paperDir().resolve("server.properties.before-servermesh-provision")));
    }

    @Test
    void applyOnlyStagesSeedAndPreservesEverythingElse() throws Exception {
        Fixture f = fixture();
        String original = Files.readString(f.properties());
        PaperShardProvisioner.Plan plan = inspect(f);
        PaperShardProvisioner.apply(plan);
        String modified = Files.readString(f.properties());
        assertTrue(modified.contains("level-seed=-7668965702420534725"));
        assertTrue(modified.contains("server-port=25701"));
        assertTrue(modified.contains("motd=Operator Paper West"));
        assertTrue(modified.contains("# Operator customized setting must survive exactly."));
        assertEquals(original, Files.readString(f.paperDir().resolve("server.properties.before-servermesh-provision")));
        assertTrue(Files.exists(plan.manifest()));
        String manifest = Files.readString(plan.manifest());
        assertTrue(manifest.contains("one-logical-world"));
        assertTrue(manifest.contains("-7668965702420534725"));
        assertFalse(Files.exists(f.paperDir().resolve("world")), "initializer must not generate world files");
        assertThrows(IllegalArgumentException.class, () -> inspect(f), "never re-stage without review");
    }

    @Test
    void existingWorldIsNeverTouchedEvenIfSeedIsDifferent() throws Exception {
        Fixture f = fixture();
        Path existing = Files.createDirectory(f.paperDir().resolve("world"));
        Files.writeString(existing.resolve("level.dat"), "do-not-touch");
        String original = Files.readString(f.properties());
        assertThrows(IllegalArgumentException.class, () -> inspect(f));
        assertEquals(original, Files.readString(f.properties()));
        assertEquals("do-not-touch", Files.readString(existing.resolve("level.dat")));
    }

    @Test
    void anotherExistingDimensionFolderAlsoBlocksUnsafeProvision() throws Exception {
        Fixture f = fixture();
        Files.createDirectory(f.paperDir().resolve("world_nether"));
        assertThrows(IllegalArgumentException.class, () -> inspect(f));
    }

    @Test
    void mismatchedExplicitSeedIsRejectedInsteadOfOverwritten() throws Exception {
        Fixture f = fixture();
        Files.writeString(f.properties(), Files.readString(f.properties())
                .replace("level-seed=", "level-seed=999"));
        assertThrows(IllegalArgumentException.class, () -> inspect(f));
    }

    @Test
    void rejectsIncorrectShardAndMisleadingWorldSettings() throws Exception {
        Fixture f = fixture();
        Files.writeString(f.paperConfig(), Files.readString(f.paperConfig()).replace("shardId: west", "shardId: not-configured"));
        assertThrows(IllegalArgumentException.class, () -> inspect(f));

        Files.writeString(f.paperConfig(), Files.readString(f.paperConfig()).replace("shardId: not-configured", "shardId: west"));
        Files.writeString(f.properties(), Files.readString(f.properties()).replace("level-type=minecraft:normal", "level-type=minecraft:flat"));
        assertThrows(IllegalArgumentException.class, () -> inspect(f));
    }

    @Test
    void refusesProfileVersionMismatchAndCustomDatapacks() throws Exception {
        Fixture f = fixture();
        ObjectMapper mapper = new ObjectMapper();
        GatewayConfig config = mapper.readValue(f.gateway().toFile(), GatewayConfig.class);
        config.worldProfile.minecraftVersion = "1.21.8";
        mapper.writeValue(f.gateway().toFile(), config);
        assertThrows(IllegalArgumentException.class, () -> inspect(f));

        config.worldProfile.minecraftVersion = "1.21.7";
        config.worldProfile.dimensions.get(0).enabledDatapacks = List.of("vanilla", "file/custom");
        mapper.writeValue(f.gateway().toFile(), config);
        assertThrows(IllegalArgumentException.class, () -> inspect(f));
    }

    @Test
    void operatorEditingPropertiesBetweenDryRunAndApplyStopsStage() throws Exception {
        Fixture f = fixture();
        PaperShardProvisioner.Plan plan = inspect(f);
        String changed = Files.readString(f.properties()).replace("server-port=25701", "server-port=25710");
        Files.writeString(f.properties(), changed);
        assertThrows(java.io.IOException.class, () -> PaperShardProvisioner.apply(plan));
        assertEquals(changed, Files.readString(f.properties()));
        assertFalse(Files.exists(plan.manifest()));
        assertFalse(Files.exists(f.paperDir().resolve("server.properties.before-servermesh-provision")));
    }

    @Test
    void worldArrivingBetweenDryRunAndApplyStopsStage() throws Exception {
        Fixture f = fixture();
        PaperShardProvisioner.Plan plan = inspect(f);
        String original = Files.readString(f.properties());
        Files.createDirectory(f.paperDir().resolve("world"));
        assertThrows(java.io.IOException.class, () -> PaperShardProvisioner.apply(plan));
        assertEquals(original, Files.readString(f.properties()));
        assertFalse(Files.exists(plan.manifest()));
    }
}
