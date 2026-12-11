package com.servermesh.paper.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PaperConfigMigrationTest {
    @Test
    void preservesLiveShardPortsBoundsAndTcpSecrets() {
        YamlConfiguration current = new YamlConfiguration();
        current.set("shardId", "overworld-main-west");
        current.set("controlPort", 25711);
        current.set("persistentTransport.gatewayHost", "172.20.0.1");
        current.set("nativeChunkTransport.enabled", true);
        current.set("nativeChunkTransport.sharedSecret", "private-test-secret");
        current.set("bounds.maxX", -1);
        current.set("customOperatorSetting", "preserve");

        YamlConfiguration defaults = new YamlConfiguration();
        defaults.set("shardId", "example");
        defaults.set("controlPort", 25611);
        defaults.set("persistentTransport.gatewayHost", "127.0.0.1");
        defaults.set("nativeChunkTransport.enabled", false);
        defaults.set("nativeChunkTransport.sharedSecret", "");
        defaults.set("bounds.maxX", 30000000);
        defaults.set("chunkNativeAsyncAssemblyEnabled", true);
        defaults.set("chunkSnapshotCache.enabled", true);

        PaperConfigMigration.Audit audit = PaperConfigMigration.compare(current, defaults);
        assertEquals("overworld-main-west", current.getString("shardId"));
        assertEquals(25711, current.getInt("controlPort"));
        assertEquals("172.20.0.1", current.getString("persistentTransport.gatewayHost"));
        assertTrue(current.getBoolean("nativeChunkTransport.enabled"));
        assertEquals("private-test-secret", current.getString("nativeChunkTransport.sharedSecret"));
        assertEquals(-1, current.getInt("bounds.maxX"));
        assertEquals("preserve", current.getString("customOperatorSetting"));
        assertTrue(current.getBoolean("chunkNativeAsyncAssemblyEnabled"));
        assertTrue(current.getBoolean("chunkSnapshotCache.enabled"));
        assertTrue(audit.missing().contains("chunkNativeAsyncAssemblyEnabled"));
        assertTrue(audit.unknown().contains("customOperatorSetting"));
    }

    @Test
    void idempotentAfterFirstMerge() {
        YamlConfiguration current = new YamlConfiguration();
        YamlConfiguration defaults = new YamlConfiguration();
        defaults.set("persistentTransport.enabled", true);
        assertEquals(1, PaperConfigMigration.compare(current, defaults).missing().size());
        assertTrue(PaperConfigMigration.compare(current, defaults).missing().isEmpty());
    }
}
