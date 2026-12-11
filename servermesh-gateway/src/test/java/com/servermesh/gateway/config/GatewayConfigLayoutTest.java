package com.servermesh.gateway.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class GatewayConfigLayoutTest {
    @TempDir Path temp;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void compactGroupedSampleIsSemanticallyIdenticalToFullOriginalReference() throws Exception {
        Path compactPath = Path.of("..", "configs", "gateway.json");
        Path referencePath = Path.of("..", "configs", "gateway.full-reference.json");
        assertTrue(Files.isRegularFile(compactPath), "compact sample missing");
        assertTrue(Files.isRegularFile(referencePath), "full reference missing");
        JsonNode compact = MAPPER.readTree(compactPath.toFile());
        JsonNode full = MAPPER.readTree(referencePath.toFile());
        assertEquals(2, compact.path("formatVersion").asInt());
        assertEquals(2, full.path("formatVersion").asInt());
        assertTrue(full.path("portalPreview").size() >= 120);

        GatewayConfig compactConfig = MAPPER.treeToValue(
                GatewayConfigLayout.flatten(MAPPER, compact), GatewayConfig.class);
        GatewayConfig fullConfig = MAPPER.treeToValue(
                GatewayConfigLayout.flatten(MAPPER, full), GatewayConfig.class);

        assertEquals(MAPPER.valueToTree(fullConfig), MAPPER.valueToTree(compactConfig),
                "removing sample keys must NEVER silently change effective Gateway behavior");
        assertEquals(3, compactConfig.shards.size());
        assertEquals("tcp-only", compactConfig.nodeTransport);
        assertTrue(compactConfig.chunkSnapshotBinaryTransportEnabled);
    }

    @Test
    void everyKnownGatewayConfigFieldBelongsToOneGroupAndRoundTripsExactly() throws Exception {
        ObjectNode existing = MAPPER.valueToTree(new GatewayConfig());
        existing.put("listenPort", 25588);
        existing.put("nativeChunkTransportSharedSecret", "PRIVATE-test-0123456789");
        existing.put("persistentTransportPort", 25700);
        existing.with("worldProfile").put("revision", "r42");

        ObjectNode grouped = GatewayConfigLayout.organize(MAPPER, existing);
        ObjectNode restored = GatewayConfigLayout.flatten(MAPPER, grouped);
        assertEquals(existing, restored);
        assertEquals(25588, restored.path("listenPort").asInt());
        assertEquals("PRIVATE-test-0123456789",
                grouped.path("transport").path("nativeChunkTransportSharedSecret").asText());
        assertEquals("r42", grouped.path("world").path("worldProfile").path("revision").asText());
        assertFalse(grouped.has("listenPort"), "new layout must not also duplicate top-level keys");
    }

    @Test
    void generatedFreshStarterIsCompactButEffectiveDefaultsDoNotChange() throws Exception {
        GatewayConfig defaults = new GatewayConfig();
        ObjectNode starter = GatewayConfigLayout.starter(MAPPER, defaults);
        ObjectNode plain = GatewayConfigLayout.flatten(MAPPER, starter);
        assertTrue(plain.size() < 60, "starter should be easy to configure");
        assertEquals(2, starter.path("formatVersion").asInt());
        assertTrue(starter.path("transport").has("nativeChunkTransportSharedSecret"));
        assertTrue(starter.path("routing").has("shards"));
        assertEquals(MAPPER.valueToTree(defaults),
                MAPPER.valueToTree(MAPPER.treeToValue(plain, GatewayConfig.class)));
    }

    @Test
    void existingFlatConfigRemainsSupportedWithoutChanges() throws Exception {
        ObjectNode original = (ObjectNode) MAPPER.readTree("""
                {
                    "listenPort": 25588,
                    "persistentTransportHost": "10.0.200.5",
                    "shards": [{"shardId":"east", "endpoint":"http://127.0.0.1:25712", "bounds":{"minX":0,"maxX":100,"minZ":0,"maxZ":100}}]
                }
                """);
        assertFalse(GatewayConfigLayout.isGrouped(original));
        assertEquals(original, GatewayConfigLayout.flatten(MAPPER, original));
        assertEquals(25588,
                MAPPER.treeToValue(GatewayConfigLayout.flatten(MAPPER, original),
                        GatewayConfig.class).listenPort);
    }

    @Test
    void ambiguousOrUnknownGroupedOptionsAreRejected() throws Exception {
        assertThrows(IOException.class, () -> GatewayConfigLayout.flatten(MAPPER,
                MAPPER.readTree("{\"formatVersion\":3}")));
        assertThrows(IOException.class, () -> GatewayConfigLayout.flatten(MAPPER,
                MAPPER.readTree("{\"formatVersion\":2,\"transport\":{\"listenPort\":25588}}")));
        assertThrows(IOException.class, () -> GatewayConfigLayout.flatten(MAPPER,
                MAPPER.readTree("{\"formatVersion\":2,\"transport\":{\"persistentTransprotPort\":25700}}")));
        assertThrows(IOException.class, () -> GatewayConfigLayout.flatten(MAPPER,
                MAPPER.readTree("{\"formatVersion\":2,\"secrets\":{\"anything\":true}}")));
        assertThrows(IOException.class, () -> GatewayConfigLayout.flatten(MAPPER,
                MAPPER.readTree("{\"formatVersion\":2,\"transport\":true}")));
    }

    @Test
    void legacyMigrationCreatesSecureReviewableOrganizedPreviewWithoutOverwritingLive() throws Exception {
        Path path = temp.resolve("gateway.json");
        String raw = "{\"listenPort\":25588,\"nativeChunkTransportSharedSecret\":\"PRIVATE-ABC\","
                + "\"worldProfile\":{\"enabled\":false,\"revision\":\"r12\"}}";
        Files.writeString(path, raw);
        GatewayConfigMigration.Audit audit = GatewayConfigMigration.audit(MAPPER, path);
        assertTrue(audit.organizedPreviewExists());
        assertEquals(raw, Files.readString(path), "never rewrite deployed config");
        ObjectNode organized = (ObjectNode) MAPPER.readTree(audit.organizedPreview().toFile());
        assertEquals(2, organized.path("formatVersion").asInt());
        ObjectNode restored = GatewayConfigLayout.flatten(MAPPER, organized);
        assertEquals(25588, restored.path("listenPort").asInt());
        assertEquals("PRIVATE-ABC", restored.path("nativeChunkTransportSharedSecret").asText());
        assertEquals("r12", restored.path("worldProfile").path("revision").asText());

        Files.writeString(audit.organizedPreview(), "operator reviewed");
        GatewayConfigMigration.audit(MAPPER, path);
        assertEquals("operator reviewed", Files.readString(audit.organizedPreview()),
                "never overwrite operator-owned preview");
    }

    @Test
    void groupedConfigIsNotFloodedWithHundredsOfMissingDefaultWarnings() throws Exception {
        Path file = temp.resolve("gateway.json");
        Files.writeString(file, "{\"formatVersion\":2,\"server\":{\"listenPort\":25588}}");
        GatewayConfigMigration.Audit audit = GatewayConfigMigration.audit(MAPPER, file);
        assertTrue(audit.missing().isEmpty());
        assertTrue(audit.unknown().isEmpty());
        assertFalse(Files.exists(audit.preview()));
        assertFalse(Files.exists(audit.organizedPreview()));
    }
}
