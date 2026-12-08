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
    void publisherRefusesEvenCorrectHmacWithoutMutualTlsClientCertificate() throws Exception {
        GatewayBootstrapProfiles publisher = new GatewayBootstrapProfiles(configured(), new ObjectMapper());
        assertEquals(1, publisher.allowedShards());
        try (ServerSocket listener = new ServerSocket(0);
             Socket client = new Socket("127.0.0.1", listener.getLocalPort());
             Socket accepted = listener.accept()) {
            assertThrows(java.io.IOException.class, () -> publisher.serve(accepted));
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
