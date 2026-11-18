package com.servermesh.gateway.provision;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.world.BootstrapProfileProtocol;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.config.WorldProfileSettings;
import org.junit.jupiter.api.Test;

import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class GatewayBootstrapProfilesTest {
    private static final String KEY =
            "397ad67931886bb2ea676cbb91437aa2d63ee7c11a1325523d101423a64c6f7a";

    private static GatewayConfig configured() {
        GatewayConfig c = new GatewayConfig();
        c.worldProfile.profileId = "main-world";
        c.worldProfile.revision = "r1";
        c.worldProfile.minecraftVersion = "1.21.7";
        WorldProfileSettings.Dimension overworld = new WorldProfileSettings.Dimension();
        overworld.dimension = "minecraft:overworld";
        overworld.seed = -5003028463975071187L;
        overworld.minY = -64;
        overworld.maxY = 320;
        overworld.environment = "NORMAL";
        overworld.generator = "vanilla";
        overworld.enabledDatapacks = List.of("paper", "vanilla", "file/bukkit");
        c.worldProfile.dimensions = List.of(overworld);
        c.worldProfile.bootstrap.enabled = true;
        c.worldProfile.bootstrap.shardSecrets.put("east", KEY);
        return c;
    }

    @Test
    void publisherReturnsOnlyAuthenticatedScopedProfile() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        GatewayBootstrapProfiles publisher = new GatewayBootstrapProfiles(configured(), mapper);
        assertEquals(1, publisher.allowedShards());
        try (ServerSocket listener = new ServerSocket(0)) {
            CompletableFuture<Void> server = CompletableFuture.runAsync(() -> {
                try (Socket socket = listener.accept()) {
                    socket.setSoTimeout(3000);
                    // Production transport consumes the four-byte SMBP magic.
                    byte[] magic = socket.getInputStream().readNBytes(4);
                    assertArrayEquals(new byte[]{0x53, 0x4d, 0x42, 0x50}, magic);
                    publisher.serve(socket);
                } catch (Exception e) { throw new RuntimeException(e); }
            });
            try (Socket client = new Socket("127.0.0.1", listener.getLocalPort())) {
                client.setSoTimeout(3000);
                byte[] payload = BootstrapProfileProtocol.fetch(client, "east", KEY);
                JsonNode profile = mapper.readTree(payload);
                assertEquals("east", profile.get("shardId").asText());
                assertEquals("1.21.7", profile.get("minecraftVersion").asText());
                assertEquals(-5003028463975071187L, profile.get("seed").asLong());
                assertFalse(profile.has("shardSecrets"));
                assertFalse(profile.has("nativeChunkTransportSharedSecret"));
                assertFalse(profile.has("shards"));
                assertFalse(profile.has("listenPort"));
            }
            server.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void bootstrapKeysAreIndependentOfEnforcement() {
        GatewayConfig c = configured();
        assertFalse(c.worldProfile.enabled);
        assertDoesNotThrow(() -> new GatewayBootstrapProfiles(c, new ObjectMapper()));
    }

    @Test
    void unapprovedShardAndWeakSecretAreRejectedBeforeBinding() {
        GatewayConfig c = configured();
        c.worldProfile.bootstrap.shardSecrets.put("unconfigured", KEY);
        assertThrows(IllegalArgumentException.class,
                () -> new GatewayBootstrapProfiles(c, new ObjectMapper()));
        c.worldProfile.bootstrap.shardSecrets.remove("unconfigured");
        c.worldProfile.bootstrap.shardSecrets.put("east", "weak");
        assertThrows(IllegalArgumentException.class,
                () -> new GatewayBootstrapProfiles(c, new ObjectMapper()));
    }
}
