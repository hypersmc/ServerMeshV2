package com.servermesh.gateway.provision;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.MeshDimension;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.config.WorldProfileSettings;

import net.minestom.server.MinecraftServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Explicit, offline pre-first-boot initializer for a BRAND NEW Paper Overworld.
 *
 * This tool only stages server.properties and a read-only manifest. It does
 * NOT start Paper, create world folders, alter level.dat, move existing chunks,
 * distribute datapack contents, or authorize a shard on the running gateway.
 *
 * Run against the Paper server's own directory BEFORE its first world creation.
 * The gateway's WorldProfileGuard remains the final loaded-world verifier.
 */
public final class PaperShardProvisioner {
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final Pattern YAML_TOP_LEVEL =
            Pattern.compile("^([A-Za-z][A-Za-z0-9_-]*)\\s*:\\s*(.*?)\\s*$");
    private static final Pattern PROPERTY =
            Pattern.compile("^\\s*([A-Za-z0-9_.-]+)\\s*[=:].*$");
    private static final Set<String> ALLOWED_PACKS =
            Set.of("vanilla", "paper", "file/bukkit");
    private static final String MANIFEST = ".servermesh-provision.json";
    private static final String BACKUP = "server.properties.before-servermesh-provision";

    public record Plan(
            Path paperDir,
            Path serverProperties,
            Path manifest,
            String shardId,
            String worldName,
            String dimension,
            String profileId,
            String revision,
            String minecraftVersion,
            long seed,
            List<String> enabledDatapacks,
            String originalProperties,
            String proposedProperties,
            boolean profileEnforced
    ) {}

    private PaperShardProvisioner() {}

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || List.of(args).contains("--help")) {
            System.out.println("Usage: java -cp servermesh-gateway.jar "
                    + PaperShardProvisioner.class.getName()
                    + " --gateway-config PATH --paper-dir PATH [--paper-config PATH] [--apply]");
            System.out.println("Default is read-only dry-run. --apply stages a NEW Overworld only.");
            return;
        }
        Map<String, String> options = parseArgs(args);
        Path gateway = requiredPath(options, "--gateway-config");
        Path paperDir = requiredPath(options, "--paper-dir");
        Path paperConfig = options.containsKey("--paper-config")
                ? Path.of(options.get("--paper-config"))
                : paperDir.resolve("plugins/ServerMeshPaperAdapter/config.yml");
        Plan plan = inspect(gateway, paperDir, paperConfig);
        System.out.printf("[provision] READY shard=%s world=%s dimension=%s version=%s seed=%d "
                        + "profile=%s/%s enforced=%s%n",
                plan.shardId(), plan.worldName(), plan.dimension(),
                plan.minecraftVersion(), plan.seed(), plan.profileId(), plan.revision(),
                plan.profileEnforced());
        if (!options.containsKey("--apply")) {
            System.out.println("[provision] DRY RUN ONLY: no files changed. "
                    + "Stop Paper and use --apply to stage its first world.");
            return;
        }
        apply(plan);
        System.out.printf("[provision] STAGED %s; start Paper, then verify its "
                        + "loaded world identity on the Gateway before admitting the shard%n",
                plan.manifest());
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> options = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            String key = args[i];
            if (key.equals("--apply")) {
                if (options.put(key, "true") != null) throw new IllegalArgumentException("duplicate " + key);
                continue;
            }
            if (!Set.of("--gateway-config", "--paper-dir", "--paper-config").contains(key)
                    || i + 1 >= args.length || args[i + 1].startsWith("--")) {
                throw new IllegalArgumentException("unknown or incomplete argument: " + key);
            }
            if (options.put(key, args[++i]) != null) throw new IllegalArgumentException("duplicate " + key);
        }
        return options;
    }

    private static Path requiredPath(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("missing required argument: " + key);
        }
        return Path.of(value);
    }

    /**
     * Validate the live files and prepare changes purely in memory. A failed
     * inspection never writes anything.
     */
    public static Plan inspect(Path gatewayConfig, Path paperDir, Path paperConfig) throws IOException {
        Path dir = paperDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Paper directory must exist and not be a symlink: " + dir);
        }
        if (!Files.isRegularFile(gatewayConfig, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Gateway config missing or symlink: " + gatewayConfig);
        }
        if (!Files.isRegularFile(paperConfig, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Paper adapter config missing or symlink: " + paperConfig);
        }
        GatewayConfig gateway = MAPPER.readValue(gatewayConfig.toFile(), GatewayConfig.class);
        WorldProfileSettings profile = Objects.requireNonNull(gateway.worldProfile,
                "Gateway worldProfile must be configured");
        if (profile.minecraftVersion == null || profile.minecraftVersion.isBlank()
                || profile.profileId == null || profile.profileId.isBlank()
                || profile.revision == null || profile.revision.isBlank()) {
            throw new IllegalArgumentException("Gateway worldProfile must specify profileId, revision and minecraftVersion");
        }
        if (!MinecraftServer.VERSION_NAME.equals(profile.minecraftVersion)) {
            throw new IllegalArgumentException("worldProfile Minecraft version " + profile.minecraftVersion
                    + " differs from this Gateway build " + MinecraftServer.VERSION_NAME);
        }

        Map<String, String> paper = readTopLevelPaperYaml(paperConfig);
        String shardId = required(paper, "shardId");
        String dimension = MeshDimension.normalize(required(paper, "dimension"));
        String world = required(paper, "world");
        if (!world.matches("[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("unsafe Paper world folder name: " + world);
        }
        List<ShardRoute> routes = gateway.shards.stream()
                .filter(route -> route.shardId().equals(shardId)).toList();
        if (routes.size() != 1 || !routes.get(0).dimension().equals(dimension)) {
            throw new IllegalArgumentException("Paper shardId/dimension does not match exactly one Gateway route");
        }
        if (!MeshDimension.OVERWORLD.equals(dimension)) {
            throw new IllegalArgumentException("automatic first-world staging currently supports only the Overworld; "
                    + "Nether/End and custom dimensions require their own reviewed world-init workflow");
        }
        if (profile.dimensions == null) {
            throw new IllegalArgumentException("worldProfile.dimensions is missing");
        }
        List<WorldProfileSettings.Dimension> candidates = profile.dimensions.stream()
                .filter(x -> x != null && dimension.equals(MeshDimension.normalize(x.dimension))).toList();
        if (candidates.size() != 1) {
            throw new IllegalArgumentException("expected exactly one worldProfile dimension " + dimension);
        }
        WorldProfileSettings.Dimension expected = candidates.get(0);
        if (expected.seed == null || expected.minY == null || expected.maxY == null
                || !expected.environment.equals("NORMAL")
                || expected.minY != -64 || expected.maxY != 320
                || !Objects.equals(expected.generator, "vanilla")) {
            throw new IllegalArgumentException("unsupported/missing worldgen identity: "
                    + "requires an explicit vanilla NORMAL -64..320 Overworld profile with a seed");
        }
        if (expected.enabledDatapacks == null || expected.enabledDatapacks.isEmpty()
                || !ALLOWED_PACKS.containsAll(expected.enabledDatapacks())) {
            throw new IllegalArgumentException("custom/unspecified datapack provisioning is not automatic; "
                    + "stage pack contents and verify them separately before initializing this world");
        }
        // Do not assume a matching pack *name* means matching pack bytes.
        List<String> packs = expected.enabledDatapacks.stream().distinct().sorted().toList();

        for (String sibling : List.of(world, world + "_nether", world + "_the_end")) {
            Path folder = dir.resolve(sibling);
            if (Files.exists(folder, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("existing world path detected: " + folder
                        + " (never modify existing worlds; create a NEW shard directory)");
            }
        }
        Path properties = dir.resolve("server.properties");
        if (!Files.isRegularFile(properties, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("server.properties must already exist as a regular file: " + properties);
        }

        Path manifest = dir.resolve(MANIFEST);
        if (Files.exists(manifest, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("a prior provisioning manifest exists: " + manifest
                    + " (inspect it and use a fresh shard directory instead of overwriting)");
        }

        List<String> lines = Files.readAllLines(properties, StandardCharsets.UTF_8);
        Map<String, String> values = readProperties(lines);
        if (!world.equals(values.getOrDefault("level-name", "world"))) {
            throw new IllegalArgumentException("server.properties level-name does not match Paper adapter world");
        }
        if (!"false".equalsIgnoreCase(values.get("online-mode"))) {
            throw new IllegalArgumentException("private Paper backend must explicitly set online-mode=false "
                    + "and be firewalled from public Minecraft connections");
        }
        String configuredSeed = values.getOrDefault("level-seed", "").trim();
        if (!configuredSeed.isEmpty()) {
            long stored;
            try {
                stored = Long.parseLong(configuredSeed);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("existing level-seed is not a decimal long; refusing overwrite", e);
            }
            if (stored != expected.seed.longValue()) {
                throw new IllegalArgumentException("existing server.properties level-seed differs from central profile");
            }
        }
        String levelType = values.getOrDefault("level-type", "minecraft:normal").trim().toLowerCase(Locale.ROOT);
        if (!Set.of("normal", "minecraft:normal", "default", "minecraft:default").contains(levelType)
                || !values.getOrDefault("generator-settings", "{}").trim().matches("\\{\\s*\\}")
                || !"true".equalsIgnoreCase(values.getOrDefault("generate-structures", "true"))
                || !Set.of("", "vanilla").contains(values.getOrDefault("initial-enabled-packs", "vanilla").trim())
                || !values.getOrDefault("initial-disabled-packs", "").trim().isEmpty()) {
            throw new IllegalArgumentException("server.properties contains non-default world-generation "
                    + "settings; cannot safely create a vanilla world from this profile");
        }
        String proposed = withProperty(lines, "level-seed", Long.toString(expected.seed));
        return new Plan(dir, properties, manifest, shardId, world, dimension,
                profile.profileId, profile.revision, profile.minecraftVersion,
                expected.seed, packs, Files.readString(properties, StandardCharsets.UTF_8), proposed,
                profile.enabled);
    }

    /**
     * Only apply after an operator confirms Paper is STOPPED. This stages the
     * next boot; it does not start a server or override a saved world.
     */
    public static void apply(Plan plan) throws IOException {
        // Re-evaluate world existence immediately before touching properties.
        for (String sibling : List.of(plan.worldName(), plan.worldName() + "_nether",
                plan.worldName() + "_the_end")) {
            if (Files.exists(plan.paperDir().resolve(sibling), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("world appeared before staging: " + sibling);
            }
        }
        if (Files.exists(plan.manifest(), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("provision manifest already exists; refusing to re-provision");
        }
        Path backup = plan.paperDir().resolve(BACKUP);
        if (Files.exists(backup, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("pre-provision backup already exists; refusing to overwrite");
        }

        // Reject a stale dry-run plan: no operator edits, symlink substitutions
        // or unexpected process modifications may be overwritten.
        if (!Files.isRegularFile(plan.serverProperties(), LinkOption.NOFOLLOW_LINKS)
                || !Files.readString(plan.serverProperties(), StandardCharsets.UTF_8)
                        .equals(plan.originalProperties())) {
            throw new IOException("server.properties changed after preflight; rerun a dry-run");
        }

        // The original properties file may contain RCON or query secrets.
        // Create a private backup, not a world-readable copied file.
        if (Files.getFileStore(plan.serverProperties()).supportsFileAttributeView("posix")) {
            Files.createFile(backup, PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rw-------")));
        } else {
            Files.createFile(backup);
        }
        Files.writeString(backup, plan.originalProperties(), StandardCharsets.UTF_8);
        Path temporary = Files.createTempFile(plan.paperDir(), ".servermesh-props-", ".tmp");
        try {
            if (Files.getFileStore(plan.serverProperties()).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(temporary,
                        Files.getPosixFilePermissions(plan.serverProperties()));
            }
            Files.writeString(temporary, plan.proposedProperties(), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, plan.serverProperties(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                // Never fall back to a non-atomic overwrite of startup settings.
                throw new IOException("atomic update of server.properties not supported; backup kept", ex);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }

        ObjectNode data = MAPPER.createObjectNode();
        data.put("profileId", plan.profileId());
        data.put("revision", plan.revision());
        data.put("shardId", plan.shardId());
        data.put("world", plan.worldName());
        data.put("dimension", plan.dimension());
        data.put("minecraftVersion", plan.minecraftVersion());
        data.put("seed", plan.seed());
        data.put("generator", "vanilla");
        data.putPOJO("enabledDatapacks", plan.enabledDatapacks());
        data.put("purpose", "new-world-first-boot-only; not proof of compatibility");
        // Create NEW, never overwrite a manifest. Keep it non-sensitive.
        Path manifest = Files.createFile(plan.manifest());
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(manifest.toFile(), data);
    }

    private static Map<String, String> readTopLevelPaperYaml(Path file) throws IOException {
        Map<String, String> entries = new HashMap<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.startsWith("#") || Character.isWhitespace(line.charAt(0))) continue;
            Matcher matcher = YAML_TOP_LEVEL.matcher(line);
            if (!matcher.matches()) continue;
            String value = matcher.group(2).trim();
            if ((value.startsWith("\"") && value.endsWith("\""))
                    || (value.startsWith("'") && value.endsWith("'"))) {
                value = value.substring(1, value.length() - 1);
            } else {
                int comment = value.indexOf(" #");
                if (comment >= 0) value = value.substring(0, comment).trim();
            }
            if (entries.putIfAbsent(matcher.group(1), value) != null) {
                throw new IllegalArgumentException("duplicate Paper YAML key: " + matcher.group(1));
            }
        }
        return entries;
    }

    private static String required(Map<String, String> settings, String key) {
        String value = settings.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Paper adapter config must specify " + key);
        }
        return value;
    }

    private static Map<String, String> readProperties(List<String> lines) {
        Map<String, String> values = new HashMap<>();
        for (String line : lines) {
            Matcher matcher = PROPERTY.matcher(line);
            if (!matcher.matches() || line.trim().startsWith("#")) continue;
            String key = matcher.group(1);
            int separator = line.indexOf('=', matcher.start(1) + key.length());
            if (separator < 0) separator = line.indexOf(':', matcher.start(1) + key.length());
            String value = line.substring(separator + 1).trim();
            if (values.putIfAbsent(key, value) != null) {
                throw new IllegalArgumentException("duplicate server.properties key: " + key);
            }
        }
        return values;
    }

    private static String withProperty(List<String> lines, String key, String value) {
        StringBuilder out = new StringBuilder();
        boolean found = false;
        for (String line : lines) {
            Matcher matcher = PROPERTY.matcher(line);
            if (matcher.matches() && !line.trim().startsWith("#") && matcher.group(1).equals(key)) {
                out.append(key).append('=').append(value);
                found = true;
            } else {
                out.append(line);
            }
            out.append('\n');
        }
        if (!found) out.append(key).append('=').append(value).append('\n');
        return out.toString();
    }
}
