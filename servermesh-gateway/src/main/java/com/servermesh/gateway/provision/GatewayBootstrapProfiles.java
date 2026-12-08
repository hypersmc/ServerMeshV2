package com.servermesh.gateway.provision;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.BootstrapProfileProtocol;
import com.servermesh.common.security.MeshTls;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.config.WorldProfileSettings;
import net.minestom.server.MinecraftServer;

import java.io.IOException;
import java.net.Socket;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Read-only Gateway world-profile publisher for an independently authenticated
 * pre-Paper bootstrap socket. No world files or private Gateway settings are sent.
 */
public final class GatewayBootstrapProfiles {
    private final Map<String, byte[]> profiles;
    private final Map<String, String> secrets;

    public GatewayBootstrapProfiles(GatewayConfig config, ObjectMapper mapper) {
        this(config, mapper, shardId -> null);
    }

    /**
     * A blank key in bootstrap.shardSecrets may reuse the independently
     * authenticated shard enrollment token in automatic-certificate mode.
     * Only explicitly listed shards are exported or world-profile gated.
     */
    public GatewayBootstrapProfiles(GatewayConfig config, ObjectMapper mapper,
                                    java.util.function.Function<String, String> tokenProvider) {
        WorldProfileSettings profile = Objects.requireNonNull(config.worldProfile, "worldProfile");
        if (profile.bootstrap == null || !profile.bootstrap.enabled) {
            throw new IllegalArgumentException("GatewayBootstrapProfiles requires worldProfile.bootstrap.enabled=true");
        }
        if (!config.persistentTransportEnabled) {
            throw new IllegalArgumentException("worldProfile.bootstrap requires the persistent transport listener");
        }
        if (!MinecraftServer.VERSION_NAME.equals(profile.minecraftVersion)) {
            throw new IllegalArgumentException("worldProfile Minecraft version differs from Gateway build");
        }
        if (profile.profileId == null || profile.profileId.isBlank()
                || profile.revision == null || profile.revision.isBlank()) {
            throw new IllegalArgumentException("worldProfile bootstrap requires profileId and revision");
        }
        if (profile.bootstrap.shardSecrets == null || profile.bootstrap.shardSecrets.isEmpty()) {
            throw new IllegalArgumentException("bootstrap requires a unique, configured secret per allowed shard");
        }

        Map<String, byte[]> payloads = new LinkedHashMap<>();
        Map<String, String> scopedSecrets = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : profile.bootstrap.shardSecrets.entrySet()) {
            String shard = entry.getKey();
            String secret = entry.getValue();
            if ((secret == null || secret.isBlank()) && tokenProvider != null) {
                secret = tokenProvider.apply(shard);
            }
            BootstrapProfileProtocol.validateSecret(secret);
            List<ShardRoute> routes = config.shards.stream()
                    .filter(route -> route.shardId().equals(shard)).toList();
            if (routes.size() != 1) {
                throw new IllegalArgumentException("bootstrap secret configured for missing/duplicate shard route " + shard);
            }
            ShardRoute route = routes.get(0);
            String dimension = MeshDimension.normalize(route.dimension());
            if (!MeshDimension.OVERWORLD.equals(dimension)) {
                throw new IllegalArgumentException("bootstrap auto-provisioning currently supports Overworld only: " + shard);
            }
            if (profile.dimensions == null) throw new IllegalArgumentException("worldProfile.dimensions missing");
            List<WorldProfileSettings.Dimension> matches = profile.dimensions.stream()
                    .filter(dim -> dim != null && dimension.equals(MeshDimension.normalize(dim.dimension))).toList();
            if (matches.size() != 1) {
                throw new IllegalArgumentException("bootstrap needs exactly one world profile for " + dimension);
            }
            WorldProfileSettings.Dimension expected = matches.get(0);
            if (expected.seed == null || expected.minY == null || expected.maxY == null
                    || expected.minY != -64 || expected.maxY != 320
                    || !Objects.equals(expected.environment, "NORMAL")
                    || !Objects.equals(expected.generator, "vanilla")
                    || expected.enabledDatapacks == null || expected.enabledDatapacks.isEmpty()
                    || !List.of("vanilla", "paper", "file/bukkit").containsAll(expected.enabledDatapacks)) {
                throw new IllegalArgumentException("bootstrap requires a complete vanilla Overworld profile: " + shard);
            }
            ObjectNode node = mapper.createObjectNode();
            node.put("profileId", profile.profileId);
            node.put("revision", profile.revision);
            node.put("shardId", shard);
            node.put("minecraftVersion", profile.minecraftVersion);
            node.put("dimension", dimension);
            node.put("environment", expected.environment);
            node.put("seed", expected.seed.longValue());
            node.put("minY", expected.minY);
            node.put("maxY", expected.maxY);
            node.put("generator", expected.generator);
            node.putPOJO("enabledDatapacks", expected.enabledDatapacks.stream().distinct().sorted().toList());
            byte[] bytes;
            try {
                bytes = mapper.writeValueAsBytes(node);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalArgumentException("cannot serialize bootstrap profile for " + shard, e);
            }
            if (bytes.length > BootstrapProfileProtocol.MAX_PROFILE_BYTES) {
                throw new IllegalArgumentException("bootstrap profile too large for " + shard);
            }
            payloads.put(shard, bytes);
            scopedSecrets.put(shard, secret);
        }
        this.profiles = Map.copyOf(payloads);
        this.secrets = Map.copyOf(scopedSecrets);
    }

    public void serve(Socket socket) throws IOException {
        // Do not leak a different shard's profile even if a key is misconfigured:
        // the authenticated client certificate is the shard identity boundary.
        String authorized = MeshTls.shardId(socket);
        String secret = secrets.get(authorized);
        if (secret == null) throw new IOException("client certificate shard not bootstrap-enrolled");
        String shardId = BootstrapProfileProtocol.serve(socket,
                Map.of(authorized, secret), profiles::get);
        System.out.println("[gateway] authorized bootstrap world profile shard=" + shardId);
    }

    public int allowedShards() {
        return profiles.size();
    }
}
