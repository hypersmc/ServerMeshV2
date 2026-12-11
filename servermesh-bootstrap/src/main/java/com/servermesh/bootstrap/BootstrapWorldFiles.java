package com.servermesh.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.world.MeshDimension;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Filesystem preflight before starting Paper. Never writes a saved world,
 * overwrites an existing level.dat or changes an existing world seed.
 */
public final class BootstrapWorldFiles {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern YAML = Pattern.compile("^([A-Za-z][A-Za-z0-9_-]*)\\s*:\\s*(.*?)\\s*$");
    private static final Pattern PROPERTY = Pattern.compile("^\\s*([A-Za-z0-9_.-]+)\\s*[=:].*$");
    private static final Set<String> BUILTIN_PACKS = Set.of("vanilla", "paper", "file/bukkit");
    private static final String MANIFEST = ".servermesh-provision.json";
    private static final String BACKUP = "server.properties.before-servermesh-provision";

    public enum Kind { NEW_WORLD, PROVISIONED_WORLD, UNMANAGED_WORLD }

    public record Plan(Kind kind, Path dir, Path properties, Path manifest,
                       String worldName, BootstrapWorldProfile profile,
                       String originalProperties, String proposedProperties) {}

    private BootstrapWorldFiles() {}

    public static Plan inspect(Path paperDir, Path paperConfig, BootstrapWorldProfile profile,
                               String shardId, int newServerPort,
                               boolean allowUnmanagedWorld) throws IOException {
        Objects.requireNonNull(profile, "profile");
        Path dir = paperDir.toAbsolutePath().normalize();
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Paper directory missing or symlink: " + dir);
        }
        if (!Files.isRegularFile(paperConfig, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Paper adapter config missing or symlink: " + paperConfig);
        }
        Map<String, String> config = readPaperConfig(paperConfig);
        String localShard = required(config, "shardId");
        String dimension = MeshDimension.normalize(required(config, "dimension"));
        String world = required(config, "world");

        if (!localShard.equals(shardId) || !localShard.equals(profile.shardId())) {
            throw new IOException("Paper shardId does not match authenticated Gateway profile");
        }
        if (!world.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IOException("unsafe Paper world name: " + world);
        }
        if (!MeshDimension.OVERWORLD.equals(dimension) || !dimension.equals(profile.dimension())
                || !"NORMAL".equals(profile.environment())
                || !"vanilla".equals(profile.generator())
                || profile.minY() != -64 || profile.maxY() != 320
                || !Set.of("vanilla", "paper", "file/bukkit").containsAll(profile.enabledDatapacks())
                || profile.enabledDatapacks().isEmpty()
                || blank(profile.profileId()) || blank(profile.revision())
                || blank(profile.minecraftVersion())) {
            throw new IOException("bootstrap supports only an explicit vanilla NORMAL Overworld profile "
                    + "with built-in datapacks; custom worldgen requires separate provisioning");
        }

        Path properties = dir.resolve("server.properties");
        Path manifest = dir.resolve(MANIFEST);
        boolean existing = false;
        for (String name : List.of(world, world + "_nether", world + "_the_end")) {
            if (Files.exists(dir.resolve(name), LinkOption.NOFOLLOW_LINKS)) existing = true;
        }

        if (existing) {
            if (Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS)) {
                BootstrapWorldProfile recorded = MAPPER.readValue(manifest.toFile(), BootstrapWorldProfile.class);
                if (!recorded.equals(profile)) {
                    throw new IOException("existing provisioned world profile has changed; "
                            + "never auto-migrate old world generation or revision");
                }
                checkProperties(properties, world, profile.seed());
                return new Plan(Kind.PROVISIONED_WORLD, dir, properties, manifest,
                        world, profile, null, null);
            }
            if (allowUnmanagedWorld) {
                // Explicit operator override. No file is touched and the final
                // admission decision must be made from Paper's loaded world.
                if (!Files.isRegularFile(properties, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("existing unmanaged world has no server.properties");
                }
                Map<String, String> unmanaged = readProperties(
                        Files.readAllLines(properties, StandardCharsets.UTF_8));
                if (!"false".equalsIgnoreCase(unmanaged.get("online-mode"))) {
                    throw new IOException("private Paper backend requires online-mode=false even in unmanaged override");
                }
                return new Plan(Kind.UNMANAGED_WORLD, dir, properties, manifest,
                        world, profile, null, null);
            }
            throw new IOException("existing unmanaged world detected; refusing to auto-provision. "
                    + "Use --allow-unmanaged-existing only after backup and review");
        }

        if (Files.exists(manifest, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("provisioning manifest already exists with no world; inspect before retrying");
        }
        Path backup = dir.resolve(BACKUP);
        if (Files.exists(backup, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("previous provision backup exists; inspect before retrying");
        }

        String original = null;
        String proposed;
        if (Files.exists(properties, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(properties, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("server.properties is not a regular file");
            }
            original = Files.readString(properties, StandardCharsets.UTF_8);
            Map<String, String> settings = readProperties(original.lines().toList());
            validateVanillaSettings(settings, world, profile.seed());
            proposed = updateProperty(original, "level-seed", Long.toString(profile.seed()));
        } else {
            if (newServerPort < 1 || newServerPort > 65535) {
                throw new IOException("server.properties absent: --paper-port / SERVER_PORT is required");
            }
            proposed = "online-mode=false\n"
                    + "level-name=" + world + "\n"
                    + "level-seed=" + profile.seed() + "\n"
                    + "level-type=minecraft:normal\n"
                    + "generator-settings={}\n"
                    + "generate-structures=true\n"
                    + "initial-enabled-packs=vanilla\n"
                    + "initial-disabled-packs=\n"
                    + "server-port=" + newServerPort + "\n";
        }
        return new Plan(Kind.NEW_WORLD, dir, properties, manifest, world, profile,
                original, proposed);
    }

    public static void apply(Plan plan) throws IOException {
        if (plan.kind() != Kind.NEW_WORLD) return;
        // Lock the directory across check and staging so two launcher
        // processes cannot both prepare it concurrently.
        Path lockFile = plan.dir().resolve(".servermesh-bootstrap.lock");
        try (FileChannel channel = FileChannel.open(lockFile,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock lock = channel.tryLock()) {
            if (lock == null) throw new IOException("another ServerMesh bootstrap is provisioning this directory");
            stageLocked(plan);
        } catch (java.nio.channels.OverlappingFileLockException e) {
            throw new IOException("another ServerMesh bootstrap holds the provisioning lock", e);
        }
    }

    private static void stageLocked(Plan plan) throws IOException {
        for (String sibling : List.of(plan.worldName(), plan.worldName() + "_nether",
                plan.worldName() + "_the_end")) {
            if (Files.exists(plan.dir().resolve(sibling), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("world appeared during bootstrap; aborting before any writes");
            }
        }
        Path backup = plan.dir().resolve(BACKUP);
        if (Files.exists(plan.manifest(), LinkOption.NOFOLLOW_LINKS)
                || Files.exists(backup, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("bootstrap manifest or old backup appeared; refusing overwrite");
        }
        if (plan.originalProperties() == null) {
            if (Files.exists(plan.properties(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("server.properties appeared after preflight; rerun bootstrap");
            }
        } else if (!Files.isRegularFile(plan.properties(), LinkOption.NOFOLLOW_LINKS)
                || !Files.readString(plan.properties(), StandardCharsets.UTF_8)
                        .equals(plan.originalProperties())) {
            throw new IOException("server.properties changed after preflight; rerun bootstrap");
        }

        if (plan.originalProperties() != null) {
            privateCreate(backup);
            Files.writeString(backup, plan.originalProperties(), StandardCharsets.UTF_8);
        }
        Path temporary = Files.createTempFile(plan.dir(), ".servermesh-props-", ".tmp");
        try {
            if (plan.originalProperties() != null
                    && Files.getFileStore(plan.properties()).supportsFileAttributeView("posix")) {
                Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(plan.properties()));
            }
            Files.writeString(temporary, plan.proposedProperties(), StandardCharsets.UTF_8);
            try {
                if (plan.originalProperties() != null) {
                    Files.move(temporary, plan.properties(),
                            StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } else {
                    Files.move(temporary, plan.properties(), StandardCopyOption.ATOMIC_MOVE);
                }
            } catch (AtomicMoveNotSupportedException ex) {
                throw new IOException("filesystem does not support atomic server.properties staging", ex);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        // A failed manifest write will fail startup; no Paper world is created.
        privateCreate(plan.manifest());
        MAPPER.writerWithDefaultPrettyPrinter().writeValue(plan.manifest().toFile(), plan.profile());
    }

    private static void privateCreate(Path file) throws IOException {
        if (Files.getFileStore(file.getParent()).supportsFileAttributeView("posix")) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rw-------")));
        } else {
            Files.createFile(file);
        }
    }

    private static void checkProperties(Path properties, String world, long seed) throws IOException {
        if (!Files.isRegularFile(properties, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("managed world missing server.properties");
        }
        Map<String, String> entries = readProperties(Files.readAllLines(properties, StandardCharsets.UTF_8));
        validateVanillaSettings(entries, world, seed);
        if (!Long.toString(seed).equals(entries.getOrDefault("level-seed", "").trim())) {
            throw new IOException("managed world seed was removed or rewritten");
        }
    }

    private static void validateVanillaSettings(Map<String, String> settings,
                                                String world, long seed) throws IOException {
        if (!world.equals(settings.getOrDefault("level-name", "world"))
                || !"false".equalsIgnoreCase(settings.get("online-mode"))) {
            throw new IOException("private Paper backend needs matching level-name and online-mode=false");
        }
        String value = settings.getOrDefault("level-seed", "").trim();
        if (!value.isEmpty()) {
            try {
                if (Long.parseLong(value) != seed) throw new IOException("existing level-seed conflicts with profile");
            } catch (NumberFormatException ex) {
                throw new IOException("unrecognized configured world seed: do not overwrite it", ex);
            }
        }
        if (!Set.of("minecraft:normal", "normal", "default", "minecraft:default")
                    .contains(settings.getOrDefault("level-type", "minecraft:normal").toLowerCase())
                || !settings.getOrDefault("generator-settings", "{}").trim().matches("\\{\\s*\\}")
                || !"true".equalsIgnoreCase(settings.getOrDefault("generate-structures", "true"))
                || !Set.of("", "vanilla").contains(settings.getOrDefault("initial-enabled-packs", "vanilla"))
                || !settings.getOrDefault("initial-disabled-packs", "").isBlank()) {
            throw new IOException("custom world-generation settings require manual provisioning");
        }
    }

    private static Map<String, String> readPaperConfig(Path file) throws IOException {
        Map<String, String> fields = new HashMap<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            if (line.isBlank() || line.stripLeading().startsWith("#") || Character.isWhitespace(line.charAt(0))) {
                continue;
            }
            Matcher match = YAML.matcher(line);
            if (!match.matches()) continue;
            String value = match.group(2).trim();
            if ((value.startsWith("'") && value.endsWith("'"))
                    || (value.startsWith("\"") && value.endsWith("\""))) {
                value = value.substring(1, value.length() - 1);
            } else {
                int index = value.indexOf(" #");
                if (index >= 0) value = value.substring(0, index).trim();
            }
            if (fields.putIfAbsent(match.group(1), value) != null) {
                throw new IOException("duplicate top-level Paper adapter setting " + match.group(1));
            }
        }
        return fields;
    }

    private static Map<String, String> readProperties(List<String> lines) throws IOException {
        Map<String, String> result = new HashMap<>();
        for (String line : lines) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            Matcher match = PROPERTY.matcher(line);
            if (!match.matches()) continue;
            String key = match.group(1);
            int split = line.indexOf('=', match.start(1) + key.length());
            if (split < 0) split = line.indexOf(':', match.start(1) + key.length());
            if (result.putIfAbsent(key, line.substring(split + 1).trim()) != null) {
                throw new IOException("duplicate property " + key);
            }
        }
        return result;
    }

    private static String updateProperty(String original, String key, String value) {
        StringBuilder out = new StringBuilder();
        boolean seen = false;
        for (String line : original.split("\\R", -1)) {
            Matcher match = PROPERTY.matcher(line);
            if (match.matches() && match.group(1).equals(key)
                    && !line.stripLeading().startsWith("#")) {
                out.append(key).append('=').append(value);
                seen = true;
            } else {
                out.append(line);
            }
            out.append('\n');
        }
        if (!seen) out.append(key).append('=').append(value).append('\n');
        return out.toString();
    }

    private static String required(Map<String, String> config, String key) throws IOException {
        String value = config.get(key);
        if (value == null || value.isBlank()) throw new IOException("Paper config missing " + key);
        return value;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
