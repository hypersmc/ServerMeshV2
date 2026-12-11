package com.servermesh.gateway.security;

import com.servermesh.gateway.config.GatewayConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GatewayPlayerAuthenticationTest {
    @Test
    void publicGatewayRequiresMojangByDefault() {
        GatewayConfig config = new GatewayConfig();
        assertEquals("0.0.0.0", config.listenHost);
        assertEquals("mojang", GatewayPlayerAuthentication.validate(config));
    }

    @Test
    void refusesAccidentallyPublicOfflineMode() {
        for (String host : new String[]{"0.0.0.0", "172.20.0.1", "::", "192.168.1.12"}) {
            GatewayConfig config = new GatewayConfig();
            config.listenHost = host;
            config.playerAuthenticationMode = "offline-local";
            IllegalArgumentException exception = assertThrows(IllegalArgumentException.class,
                    () -> GatewayPlayerAuthentication.validate(config));
            assertTrue(exception.getMessage().contains("loopback"));
        }
    }

    @Test
    void explicitOfflineModeCanOnlyRunOnLocalLoopback() {
        for (String host : new String[]{"127.0.0.1", "::1", "[::1]", "localhost"}) {
            GatewayConfig config = new GatewayConfig();
            config.listenHost = host;
            config.playerAuthenticationMode = "offline-local";
            assertEquals("offline-local", GatewayPlayerAuthentication.validate(config));
        }
    }

    @Test
    void rejectsUnknownAndNullModesInsteadOfFailingOpen() {
        GatewayConfig config = new GatewayConfig();
        config.playerAuthenticationMode = "auto";
        assertThrows(IllegalArgumentException.class, () -> GatewayPlayerAuthentication.validate(config));
        config.playerAuthenticationMode = null;
        assertThrows(IllegalArgumentException.class, () -> GatewayPlayerAuthentication.validate(config));
        config.playerAuthenticationMode = "";
        assertThrows(IllegalArgumentException.class, () -> GatewayPlayerAuthentication.validate(config));
    }

    @Test
    void validModeIsCaseInsensitiveButNeverChangesPublicBinding() {
        GatewayConfig config = new GatewayConfig();
        config.playerAuthenticationMode = " MOJANG ";
        assertEquals("mojang", GatewayPlayerAuthentication.validate(config));
    }
}
