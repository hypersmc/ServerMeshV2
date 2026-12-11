package com.servermesh.gateway.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class GatewayConfigMigrationTest {
    @TempDir Path root;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void keepsRealNetworkPortsCustomRoutesSecretsAndExistingWorldProfile() throws Exception {
        Path config = root.resolve("gateway.json");
        String original = """
                {
                  "listenPort": 25588,
                  "persistentTransportPort": 25700,
                  "nativeChunkTransportSharedSecret": "private-test-secret",
                  "chunkSnapshotBinaryTransportEnabled": true,
                  "persistentTransportUseForBlockMutations": true,
                  "worldProfile": {"enabled": false, "revision": "r17"},
                  "shards": [{"shardId": "overworld-main-west",
                              "endpoint": "http://172.20.0.1:25711",
                              "bounds": {"minX": -30000000, "maxX": -1, "minZ": -30000000, "maxZ": 30000000},
                              "dimension": "minecraft:overworld"}],
                  "customUnknownSetting": 123
                }
                """;
        Files.writeString(config, original);
        GatewayConfigMigration.Audit audit = GatewayConfigMigration.audit(MAPPER, config);
        assertFalse(audit.missing().isEmpty());
        assertTrue(audit.unknown().contains("customUnknownSetting"));
        assertEquals(original, Files.readString(config), "live config must never change");
        JsonNode migrated = MAPPER.readTree(audit.preview().toFile());
        assertEquals(25588, migrated.path("listenPort").asInt());
        assertEquals("private-test-secret", migrated.path("nativeChunkTransportSharedSecret").asText());
        assertTrue(migrated.path("persistentTransportUseForBlockMutations").asBoolean());
        assertEquals(25700, migrated.path("persistentTransportPort").asInt());
        assertEquals("http://172.20.0.1:25711",
                migrated.path("shards").get(0).path("endpoint").asText());
        assertEquals(-1, migrated.path("shards").get(0).path("bounds").path("maxX").asInt());
        assertEquals(1, migrated.path("shards").size(), "never manufacture shards");
        assertFalse(migrated.path("worldProfile").path("enabled").asBoolean());
        assertEquals("r17", migrated.path("worldProfile").path("revision").asText());
        assertTrue(migrated.path("worldProfile").has("profileId"), "fill only missing nested fields");
        assertTrue(migrated.path("backendPlayerLifecycleTransferEnabled").asBoolean());
        assertEquals(123, migrated.path("customUnknownSetting").asInt());
    }

    @Test
    void doesNotOverwritePreviouslyReviewedPreview() throws Exception {
        Path config = root.resolve("gateway.json");
        Files.writeString(config, "{\"listenPort\":25588}");
        GatewayConfigMigration.Audit first = GatewayConfigMigration.audit(MAPPER, config);
        assertTrue(Files.exists(first.preview()));
        Files.writeString(first.preview(), "operator-review");
        GatewayConfigMigration.audit(MAPPER, config);
        assertEquals("operator-review", Files.readString(first.preview()));
    }

    @Test
    void rejectsNonObjectConfigWithoutWritingAnything() throws Exception {
        Path config = root.resolve("gateway.json");
        Files.writeString(config, "[]");
        assertThrows(java.io.IOException.class,
                () -> GatewayConfigMigration.audit(MAPPER, config));
        assertFalse(Files.exists(root.resolve("gateway.json.migrated.json")));
    }

    @Test
    void completeEffectiveDefaultsRequireNoMigration() throws Exception {
        Path config = root.resolve("gateway.json");
        MAPPER.writeValue(config.toFile(), new GatewayConfig());
        GatewayConfigMigration.Audit audit = GatewayConfigMigration.audit(MAPPER, config);
        assertTrue(audit.missing().isEmpty());
        assertTrue(audit.unknown().isEmpty());
        assertFalse(Files.exists(audit.preview()));
    }
}
