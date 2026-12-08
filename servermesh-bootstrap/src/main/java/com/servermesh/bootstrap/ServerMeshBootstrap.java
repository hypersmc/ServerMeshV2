package com.servermesh.bootstrap;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.world.BootstrapProfileProtocol;
import com.servermesh.common.security.MeshTls;
import com.servermesh.common.security.MeshAutoNodeSecurity;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Host-neutral, Java 21+ pre-start wrapper: fetch an authenticated profile on
 * Gateway's existing transport port, stage a NEW world exactly once, then
 * forward I/O and process lifecycle to the real Paper JVM.
 *
 * Suitable for one-time Pterodactyl startup-command / Docker entrypoint setup.
 * It does NOT change the actual Paper JAR, install plugins or migrate worlds.
 */
public final class ServerMeshBootstrap {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    public static final String SECRET_ENV = "SERVERMESH_BOOTSTRAP_SECRET";

    private ServerMeshBootstrap() {}

    public static void main(String[] args) throws Exception {
        try {
            run(args);
        } catch (Exception e) {
            System.err.println("[bootstrap] REFUSED to start Paper: " + e.getMessage());
            System.exit(1);
        }
    }

    static void run(String[] args) throws Exception {
        if (args.length == 0 || Arrays.asList(args).contains("--help")) {
            System.out.println("Usage: java -jar servermesh-bootstrap.jar "
                    + "--gateway-host HOST --gateway-port 25700 --shard-id SHARD "
                    + "--paper-jar server.jar [--paper-port N] [--paper-dir DIR] "
                    + "[--paper-config FILE] [--allow-unmanaged-existing] [--dry-run] "
                    + "[-- JVM_FLAGS...]");
            System.out.println("Provide the per-shard key using environment " + SECRET_ENV
                    + " (never as a command argument).");
            return;
        }
        Map<String, String> opts = new HashMap<>();
        List<String> paperJvm = new ArrayList<>();
        boolean afterDelimiter = false;
        for (int i = 0; i < args.length; i++) {
            String key = args[i];
            if (afterDelimiter) {
                paperJvm.add(key);
                continue;
            }
            if (key.equals("--")) {
                afterDelimiter = true;
            } else if (key.equals("--dry-run") || key.equals("--allow-unmanaged-existing")) {
                if (opts.put(key, "true") != null) throw new IOException("duplicate " + key);
            } else if (List.of("--gateway-host", "--gateway-port", "--shard-id",
                    "--paper-jar", "--paper-port", "--paper-dir", "--paper-config").contains(key)) {
                if (i + 1 >= args.length) throw new IOException("missing value for " + key);
                if (opts.put(key, args[++i]) != null) throw new IOException("duplicate " + key);
            } else {
                throw new IOException("unknown Bootstrap option: " + key);
            }
        }
        String host = required(opts, "--gateway-host");
        String shardId = required(opts, "--shard-id");
        int gatewayPort = port(required(opts, "--gateway-port"), "--gateway-port");
        Path root = Path.of(opts.getOrDefault("--paper-dir", ".")).toAbsolutePath().normalize();
        Path paperJar = root.resolve(required(opts, "--paper-jar")).normalize();
        Path paperConfig = opts.containsKey("--paper-config")
                ? Path.of(opts.get("--paper-config")).toAbsolutePath()
                : root.resolve("plugins/ServerMeshPaperAdapter/config.yml");
        if (!Files.isRegularFile(paperJar, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Paper JAR missing or symlink: " + paperJar);
        }
        int paperPort = 0;
        String specifiedPort = opts.getOrDefault("--paper-port", System.getenv("SERVER_PORT"));
        if (specifiedPort != null && !specifiedPort.isBlank()) {
            paperPort = port(specifiedPort, "--paper-port/SERVER_PORT");
        }
        String secret = System.getenv(SECRET_ENV);
        if (secret == null || secret.isBlank()) {
            // Hosted servers may not allow custom environment variables.
            // When Gateway explicitly enrolled this shard for Bootstrap, the
            // same per-shard private pairing token authenticates its profile.
            secret = MeshAutoNodeSecurity.enrollmentTokenFromPaperYaml(paperConfig);
        }
        BootstrapProfileProtocol.validateSecret(secret);

        // A new Paper container cannot start the plugin before the world is
        // generated. Bootstrap therefore shares its automatic enrollment store
        // with that plugin and prepares mTLS before fetching world metadata.
        if (!MeshTls.manualEnvironmentPresent()) {
            String token = MeshAutoNodeSecurity.enrollmentTokenFromPaperYaml(paperConfig);
            var identity = MeshAutoNodeSecurity.prepare(
                    paperConfig.getParent(), host, gatewayPort, shardId, token);
            MeshTls.installAuto(identity, false);
        }

        byte[] bytes;
        try (Socket socket = MeshTls.connect(host, gatewayPort)) {
            socket.setSoTimeout(5000);
            bytes = BootstrapProfileProtocol.fetch(socket, shardId, secret);
        }
        BootstrapWorldProfile profile = MAPPER.readValue(bytes, BootstrapWorldProfile.class);
        if (!shardId.equals(profile.shardId())) {
            throw new IOException("Gateway profile shardId did not match the requested shard");
        }
        BootstrapWorldFiles.Plan plan = BootstrapWorldFiles.inspect(
                root, paperConfig, profile, shardId, paperPort,
                opts.containsKey("--allow-unmanaged-existing"));
        System.out.printf("[bootstrap] profile=%s revision=%s shard=%s Minecraft=%s world=%s action=%s%n",
                profile.profileId(), profile.revision(), shardId, profile.minecraftVersion(),
                plan.worldName(), plan.kind());

        if (opts.containsKey("--dry-run")) {
            System.out.println("[bootstrap] dry run complete; no files modified and Paper not started");
            return;
        }
        if (plan.kind() == BootstrapWorldFiles.Kind.NEW_WORLD) {
            BootstrapWorldFiles.apply(plan);
            System.out.println("[bootstrap] first-boot world settings staged; Paper can now generate its world");
        } else if (plan.kind() == BootstrapWorldFiles.Kind.UNMANAGED_WORLD) {
            System.err.println("[bootstrap] WARNING: existing unmanaged world was NOT modified; "
                    + "Gateway must validate the loaded identity before admitting this shard");
        } else {
            System.out.println("[bootstrap] existing managed world matches provisioning manifest; no changes");
        }

        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(paperJvm);
        command.add("-jar");
        command.add(paperJar.toString());
        Process paper = new ProcessBuilder(command).directory(root.toFile()).inheritIO().start();
        System.out.println("[bootstrap] launched Paper process, pid=" + paper.pid());
        Thread shutdown = new Thread(() -> {
            if (!paper.isAlive()) return;
            paper.destroy();
            try {
                if (!paper.waitFor(15, java.util.concurrent.TimeUnit.SECONDS)) {
                    paper.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                paper.destroyForcibly();
            }
        }, "servermesh-bootstrap-paper-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdown);
        int exitCode = paper.waitFor();
        Runtime.getRuntime().removeShutdownHook(shutdown);
        System.out.println("[bootstrap] Paper process exited status=" + exitCode);
        if (exitCode != 0) System.exit(exitCode);
    }

    private static String required(Map<String, String> opts, String key) throws IOException {
        String value = opts.get(key);
        if (value == null || value.isBlank()) throw new IOException("missing " + key);
        return value;
    }

    private static int port(String value, String label) throws IOException {
        try {
            int n = Integer.parseInt(value);
            if (n > 0 && n <= 65535) return n;
        } catch (NumberFormatException ignored) {}
        throw new IOException("invalid " + label + " port");
    }
}
