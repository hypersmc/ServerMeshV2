package com.servermesh.bootstrap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BootstrapWorldFilesTest {
    @TempDir Path dir;
    private static final BootstrapWorldProfile PROFILE = new BootstrapWorldProfile(
            "logical-world", "r1", "test-east", "1.21.7", "minecraft:overworld",
            "NORMAL", -7668965702420534725L, -64, 320, "vanilla",
            List.of("file/bukkit", "paper", "vanilla"));

    private Path paperConfig() throws IOException {
        Path conf = dir.resolve("plugins/ServerMeshPaperAdapter/config.yml");
        Files.createDirectories(conf.getParent());
        Files.writeString(conf, """
                shardId: test-east
                dimension: minecraft:overworld
                world: world
                host: 0.0.0.0
                controlPort: 25712
                """);
        return conf;
    }

    private BootstrapWorldFiles.Plan plan(boolean allowExisting) throws Exception {
        return BootstrapWorldFiles.inspect(dir, paperConfig(), PROFILE,
                "test-east", 25702, allowExisting);
    }

    @Test
    void generatesFreshPropertiesFromOneScopedProfileAndAllowsRestart() throws Exception {
        BootstrapWorldFiles.Plan plan = plan(false);
        assertEquals(BootstrapWorldFiles.Kind.NEW_WORLD, plan.kind());
        assertFalse(Files.exists(dir.resolve("server.properties")), "dry-run must not write");
        BootstrapWorldFiles.apply(plan);
        assertTrue(Files.readString(dir.resolve("server.properties"))
                .contains("level-seed=-7668965702420534725"));
        assertTrue(Files.readString(dir.resolve("server.properties"))
                .contains("server-port=25702"));
        assertTrue(Files.readString(dir.resolve("server.properties")).contains("online-mode=false"));
        assertFalse(Files.exists(dir.resolve("world")), "must not generate a world");
        assertTrue(Files.exists(dir.resolve(".servermesh-provision.json")));
        Files.createDirectory(dir.resolve("world"));
        assertEquals(BootstrapWorldFiles.Kind.PROVISIONED_WORLD, plan(false).kind());
    }

    @Test
    void existingWorldWithoutManifestIsBlockedAndRemainsUnmodified() throws Exception {
        Path conf = paperConfig();
        Path world = Files.createDirectory(dir.resolve("world"));
        Files.writeString(world.resolve("level.dat"), "keep-me");
        Files.writeString(dir.resolve("server.properties"), "online-mode=false\nlevel-name=world\nlevel-seed=3\n");
        assertThrows(IOException.class, () ->
                BootstrapWorldFiles.inspect(dir, conf, PROFILE, "test-east", 25702, false));
        BootstrapWorldFiles.Plan permitted = BootstrapWorldFiles.inspect(
                dir, conf, PROFILE, "test-east", 25702, true);
        assertEquals(BootstrapWorldFiles.Kind.UNMANAGED_WORLD, permitted.kind());
        BootstrapWorldFiles.apply(permitted);
        assertEquals("keep-me", Files.readString(world.resolve("level.dat")));
        assertEquals("online-mode=false\nlevel-name=world\nlevel-seed=3\n", Files.readString(dir.resolve("server.properties")));
    }

    @Test
    void preservesExistingPropertiesAndOperatorSettings() throws Exception {
        Path config = paperConfig();
        String original = """
                online-mode=false
                level-name=world
                level-seed=
                level-type=minecraft:normal
                generate-structures=true
                generator-settings={}
                server-port=25702
                motd=Welcome to Paper
                """;
        Files.writeString(dir.resolve("server.properties"), original);
        BootstrapWorldFiles.Plan plan = BootstrapWorldFiles.inspect(
                dir, config, PROFILE, "test-east", 25702, false);
        BootstrapWorldFiles.apply(plan);
        String current = Files.readString(dir.resolve("server.properties"));
        assertTrue(current.contains("level-seed=-7668965702420534725"));
        assertTrue(current.contains("motd=Welcome to Paper"));
        assertTrue(current.contains("server-port=25702"));
        assertEquals(original, Files.readString(dir.resolve("server.properties.before-servermesh-provision")));
    }

    @Test
    void refusesOperatorEditsBetweenValidationAndStaging() throws Exception {
        BootstrapWorldFiles.Plan plan = plan(false);
        Files.writeString(dir.resolve("server.properties"), "manually created by operator");
        assertThrows(IOException.class, () -> BootstrapWorldFiles.apply(plan));
        assertEquals("manually created by operator",
                Files.readString(dir.resolve("server.properties")));
        assertFalse(Files.exists(dir.resolve(".servermesh-provision.json")));
    }

    @Test
    void refusesAlreadyGeneratedWorldBeforeAnyWrites() throws Exception {
        BootstrapWorldFiles.Plan plan = plan(false);
        Path world = Files.createDirectory(dir.resolve("world"));
        Files.writeString(world.resolve("level.dat"), "original");
        assertThrows(IOException.class, () -> BootstrapWorldFiles.apply(plan));
        assertEquals("original", Files.readString(world.resolve("level.dat")));
        assertFalse(Files.exists(dir.resolve("server.properties")));
    }

    @Test
    void rejectsConflictingProfileOrGeneratorAndNeverChangesWorld() throws Exception {
        Path config = paperConfig();
        Files.writeString(dir.resolve("server.properties"), """
                online-mode=false
                level-name=world
                level-seed=999
                level-type=minecraft:normal
                """);
        assertThrows(IOException.class, () ->
                BootstrapWorldFiles.inspect(dir, config, PROFILE, "test-east", 25702, false));
        Files.writeString(dir.resolve("server.properties"), """
                online-mode=false
                level-name=world
                level-seed=
                level-type=minecraft:flat
                """);
        assertThrows(IOException.class, () ->
                BootstrapWorldFiles.inspect(dir, config, PROFILE, "test-east", 25702, false));
    }

    @Test
    void refusesChangedProfileOnPreviouslyProvisionedWorld() throws Exception {
        BootstrapWorldFiles.apply(plan(false));
        Files.createDirectory(dir.resolve("world"));
        BootstrapWorldProfile revised = new BootstrapWorldProfile(
                "logical-world", "r2", "test-east", "1.21.7", "minecraft:overworld",
                "NORMAL", PROFILE.seed(), -64, 320, "vanilla", PROFILE.enabledDatapacks());
        assertThrows(IOException.class, () -> BootstrapWorldFiles.inspect(
                dir, paperConfig(), revised, "test-east", 25702, false));
    }

    @Test
    void refusesMismatchedShardEvenBeforeFirstWorldIsGenerated() throws Exception {
        assertThrows(IOException.class, () -> BootstrapWorldFiles.inspect(
                dir, paperConfig(), PROFILE, "test-west", 25702, false));
    }
}
