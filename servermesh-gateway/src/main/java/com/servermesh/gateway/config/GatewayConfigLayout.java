package com.servermesh.gateway.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Human-oriented grouped gateway.json v2 format.
 *
 * The runtime GatewayConfig remains flat for compatibility with the rest of
 * ServerMesh. This adapter is lossless: both old flat JSON and new grouped JSON
 * represent identical fields and values; no state, secrets or shard routes are
 * invented or rewritten. Unknown grouped keys / misplaced keys fail closed.
 */
public final class GatewayConfigLayout {
    public static final String VERSION_KEY = "formatVersion";
    public static final int VERSION = 2;

    private static final String[] GROUP_ORDER = {
            "server", "world", "routing", "transport", "backendPlayers",
            "chunks", "health", "portals", "portalPreview", "portalProjection",
            "players", "entities", "combat", "diagnostics"
    };
    private static final Set<String> GROUP_NAMES = Set.of(GROUP_ORDER);

    private GatewayConfigLayout() {}

    public static boolean isGrouped(JsonNode raw) {
        return raw != null && raw.isObject() && raw.has(VERSION_KEY);
    }

    /** Normalize file syntax before binding GatewayConfig; never mutate source. */
    public static ObjectNode flatten(ObjectMapper mapper, JsonNode raw) throws IOException {
        if (!(raw instanceof ObjectNode root)) {
            throw new IOException("gateway.json root must be a JSON object");
        }
        if (!isGrouped(root)) return root.deepCopy();
        if (!root.path(VERSION_KEY).isIntegralNumber() || root.path(VERSION_KEY).asInt() != VERSION) {
            throw new IOException("unsupported gateway config formatVersion; expected " + VERSION);
        }
        ObjectNode known = mapper.valueToTree(new GatewayConfig());
        ObjectNode flat = mapper.createObjectNode();
        var top = root.fields();
        while (top.hasNext()) {
            var section = top.next();
            String name = section.getKey();
            if (VERSION_KEY.equals(name)) continue;
            if (!GROUP_NAMES.contains(name)) {
                throw new IOException("unknown config section '" + name
                        + "'; grouped format requires section names from the reference");
            }
            if (!(section.getValue() instanceof ObjectNode values)) {
                throw new IOException("config section '" + name + "' must contain a JSON object");
            }
            var fields = values.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                String key = field.getKey();
                if (!known.has(key)) {
                    throw new IOException("unknown gateway setting '" + name + "." + key + "'");
                }
                String expected = groupFor(key);
                if (!expected.equals(name)) {
                    throw new IOException("gateway setting '" + key + "' belongs under '" + expected
                            + "', not '" + name + "'");
                }
                if (flat.has(key)) {
                    throw new IOException("duplicate gateway setting across sections: " + key);
                }
                flat.set(key, field.getValue().deepCopy());
            }
        }
        return flat;
    }

    /**
     * Fresh installs receive a concise, safe starter rather than a 289-option
     * full dump. Omitted values are exactly the runtime Java defaults.
     */
    public static ObjectNode starter(ObjectMapper mapper, GatewayConfig defaults) throws IOException {
        Set<String> visible = Set.of(
                "listenHost", "listenPort", "playerAuthenticationMode", "defaultGameMode",
                "spawnX", "spawnY", "spawnZ", "spawnDimension",
                "worldProfile", "defaultDimension",
                "shards", "handoffHysteresisBlocks", "handoffCooldownMillis",
                "nodeTransport", "autoMeshCertificates", "persistentTransportEnabled", "persistentTransportHost",
                "persistentTransportPort", "persistentTransportRequestReplyEnabled",
                "persistentTransportHeartbeatTimeoutMillis", "chunkSnapshotBinaryTransportEnabled",
                "nativeChunkTransportSharedSecret", "nativeChunkTransportTimeoutMillis",
                "backendPlayerSessionsEnabled", "backendPlayerSessionShardIds",
                "streamRadiusChunks", "prewarmRadiusChunks",
                "shardHealthIntervalMillis", "shardHealthFailureThreshold",
                "portalTransferEnabled", "netherPortalTransferEnabled", "endPortalTransferEnabled",
                "portalPreviewEnabled", "portalThroughEntityProjectionEnabled",
                "portalThroughPlayerProjectionEnabled", "playerLocationPersistenceEnabled",
                "playerLocationPersistenceFile", "entityStreamIntervalMillis",
                "playerAttackDamage");
        ObjectNode full = mapper.valueToTree(defaults);
        ObjectNode minimal = mapper.createObjectNode();
        for (String key : visible) {
            if (!full.has(key)) throw new IOException("missing starter GatewayConfig setting " + key);
            minimal.set(key, full.get(key).deepCopy());
        }
        return organize(mapper, minimal);
    }

    /** Organize existing explicitly configured fields, without adding defaults. */
    public static ObjectNode organize(ObjectMapper mapper, JsonNode legacy) throws IOException {
        if (!(legacy instanceof ObjectNode root)) {
            throw new IOException("gateway.json root must be a JSON object");
        }
        ObjectNode flat = flatten(mapper, root);
        ObjectNode known = mapper.valueToTree(new GatewayConfig());
        ObjectNode grouped = mapper.createObjectNode();
        grouped.put(VERSION_KEY, VERSION);
        Map<String, ObjectNode> sections = new LinkedHashMap<>();
        for (String name : GROUP_ORDER) sections.put(name, mapper.createObjectNode());
        var fields = flat.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            String key = field.getKey();
            if (!known.has(key)) {
                throw new IOException("cannot organize unknown flat setting '" + key
                        + "' without risking data loss; review that setting first");
            }
            sections.get(groupFor(key)).set(key, field.getValue().deepCopy());
        }
        for (var entry : sections.entrySet()) {
            if (!entry.getValue().isEmpty()) grouped.set(entry.getKey(), entry.getValue());
        }
        return grouped;
    }

    /** Stable, exhaustive mapping of GatewayConfig's current public fields. */
    public static String groupFor(String key) {
        if (Set.of("listenHost", "listenPort", "playerAuthenticationMode",
                "defaultGameMode", "spawnX", "spawnY", "spawnZ",
                "spawnYaw", "spawnPitch", "spawnDimension").contains(key)) return "server";

        if (key.equals("worldProfile") || key.equals("defaultDimension") || key.startsWith("worldEnvironment")) return "world";

        if (key.equals("autoMeshCertificates")
                || key.equals("nodeTransport") || key.startsWith("persistentTransport")
                || key.startsWith("nativeChunk")
                || key.equals("chunkSnapshotBinaryTransportEnabled")) return "transport";

        if (key.equals("shards") || key.startsWith("handoff")
                || key.startsWith("shardRecovery")) return "routing";

        if (key.startsWith("backendPlayer")) return "backendPlayers";

        if (key.startsWith("shardHealth") || key.equals("shardInitialOnlineSuccessThreshold")
                || Set.of("blockMovementIntoOfflineShards",
                        "freezePlayersWhenAuthorityShardUnavailable",
                        "repromotePlayersAfterAuthorityShardRecovery",
                        "clearStaleStateWhenShardUnavailable").contains(key)) return "health";

        if (key.startsWith("portalPreview")) return "portalPreview";
        if (key.startsWith("portalThrough")) return "portalProjection";

        if (key.startsWith("portalTransfer") || key.startsWith("netherPortal")
                || key.startsWith("endPortal") || key.startsWith("requirePortal")
                || key.startsWith("portalTarget")
                || key.startsWith("clientDimensionTypeSwitching")) return "portals";

        if (key.startsWith("entity") || key.startsWith("meshEntity")
                || key.startsWith("paperEntityDelta")) return "entities";

        if (key.startsWith("playerAttack") || key.startsWith("playerDamage")
                || key.startsWith("playerKnockback") || key.startsWith("playerRespawn")
                || key.startsWith("playerFallDamage") || key.startsWith("playerBedRespawn")
                || key.startsWith("forceLoadBed") || key.startsWith("freezeDead")) return "combat";

        if (key.startsWith("player") || key.startsWith("restorePersisted")
                || key.startsWith("safeJoin") || key.startsWith("authority")
                || key.startsWith("allowPlayerFile") || key.startsWith("paperLiveBlock")
                || key.startsWith("blockInteraction") || key.startsWith("paperDoor")) return "players";

        if (key.startsWith("stream") || key.startsWith("prewarm")
                || key.startsWith("chunkStream")) return "chunks";

        if (key.startsWith("coreTest") || key.endsWith("Debug")) return "diagnostics";

        throw new IllegalArgumentException("Unclassified GatewayConfig field " + key
                + "; update GatewayConfigLayout before adding new settings");
    }
}
