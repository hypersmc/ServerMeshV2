package com.servermesh.gateway.security;

import com.servermesh.gateway.config.GatewayConfig;
import net.minestom.server.extras.MojangAuth;

import java.util.Locale;
import java.util.Objects;

/**
 * The public gateway is the identity authority. Paper backends are private,
 * ticketed, offline-mode Minecraft protocol sessions and must never replace
 * Mojang session validation at the public ingress.
 *
 * Uses Minestom's built-in encrypted login and session server verification,
 * before a Player exists or any ServerMesh persistence is accessed.
 */
public final class GatewayPlayerAuthentication {
    public static final String MOJANG = "mojang";
    public static final String OFFLINE_LOCAL = "offline-local";

    private GatewayPlayerAuthentication() {}

    /**
     * Reject accidental insecure configurations before binding the listener.
     * Offline testing is explicitly limited to a loopback listener.
     */
    public static String validate(GatewayConfig config) {
        Objects.requireNonNull(config, "config");
        String value = config.playerAuthenticationMode;
        if (value == null) {
            throw new IllegalArgumentException("playerAuthenticationMode must be 'mojang' or 'offline-local'");
        }
        String mode = value.strip().toLowerCase(Locale.ROOT);
        if (MOJANG.equals(mode)) return mode;
        if (OFFLINE_LOCAL.equals(mode)) {
            String host = config.listenHost;
            if (!"127.0.0.1".equals(host) && !"::1".equals(host) && !"[::1]".equals(host)
                    && !"localhost".equalsIgnoreCase(host)) {
                throw new IllegalArgumentException(
                        "offline-local player authentication is only allowed with a loopback listenHost. "
                                + "Use playerAuthenticationMode='mojang' for a public gateway.");
            }
            return mode;
        }
        throw new IllegalArgumentException("unsupported playerAuthenticationMode '" + value
                + "' (expected 'mojang' or 'offline-local')");
    }

    /** Call only after MinecraftServer.init(), and before server.start(). */
    public static void enable(String validatedMode) {
        if (MOJANG.equals(validatedMode)) {
            MojangAuth.init();
            if (!MojangAuth.isEnabled() || MojangAuth.getKeyPair() == null) {
                throw new IllegalStateException("Minestom Mojang authentication failed to initialize");
            }
            System.out.println("[gateway] public player authentication: Mojang online-mode REQUIRED"
                    + " (encrypted login + session verification; failures rejected)");
        } else if (OFFLINE_LOCAL.equals(validatedMode)) {
            if (MojangAuth.isEnabled()) {
                throw new IllegalStateException("offline-local mode cannot coexist with Mojang authentication");
            }
            System.err.println("[gateway] WARNING: offline-local player login is UNAUTHENTICATED;"
                    + " loopback development only");
        } else {
            throw new IllegalArgumentException("player authentication mode has not been validated");
        }
    }
}
