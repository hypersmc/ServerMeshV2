package com.servermesh.gateway.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Creates an opt-in migration PREVIEW next to the real gateway.json.
 * Existing settings (including nested worldProfile values, shard routes and
 * transport secrets) take priority over the defaults in GatewayConfig.
 *
 * No changes are ever written to the configuration that the server reads.
 */
public final class GatewayConfigMigration {
    public record Audit(List<String> missing, List<String> unknown,
                        Path preview, boolean previewExists,
                        Path organizedPreview, boolean organizedPreviewExists) {
        public Audit {
            missing = List.copyOf(missing);
            unknown = List.copyOf(unknown);
        }
    }

    private GatewayConfigMigration() {}

    public static Audit audit(ObjectMapper mapper, Path source) throws IOException {
        JsonNode raw = mapper.readTree(source.toFile());
        if (!(raw instanceof ObjectNode existing)) {
            throw new IOException("gateway.json must contain a JSON object");
        }
        Path preview = Path.of(source.toString() + ".migrated.json");
        Path organized = Path.of(source.toString() + ".organized.json");
        // Organized v2 config intentionally omits most Java defaults. Don't
        // flood its logs with hundreds of "missing" keys or rewrite it.
        if (GatewayConfigLayout.isGrouped(existing)) {
            GatewayConfigLayout.flatten(mapper, existing);
            return new Audit(List.of(), List.of(), preview, Files.exists(preview),
                    organized, Files.exists(organized));
        }
        ObjectNode defaults = mapper.valueToTree(new GatewayConfig());
        ObjectNode proposal = existing.deepCopy();
        List<String> missing = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        compareAndMerge(defaults, proposal, "", missing, unknown);

        boolean previewExists = Files.exists(preview);
        if (!missing.isEmpty() && !previewExists) {
            privateCreate(source, preview);
            mapper.writerWithDefaultPrettyPrinter().writeValue(preview.toFile(), proposal);
            previewExists = true;
        }
        // Never organize unknown settings: the operator must review them
        // before any normalization to avoid hiding legacy custom options.
        boolean organizedExists = Files.exists(organized);
        if (unknown.isEmpty() && !organizedExists) {
            privateCreate(source, organized);
            mapper.writerWithDefaultPrettyPrinter().writeValue(
                    organized.toFile(), GatewayConfigLayout.organize(mapper, existing));
            organizedExists = true;
        }
        return new Audit(missing, unknown, preview, previewExists,
                organized, organizedExists);
    }

    private static void privateCreate(Path source, Path destination) throws IOException {
        // Previews contain real private endpoints and potentially transport
        // credentials: never create them world-readable.
        if (Files.getFileStore(source).supportsFileAttributeView("posix")) {
            Files.createFile(destination, PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rw-------")));
        } else {
            Files.createFile(destination);
        }
    }

    private static void compareAndMerge(ObjectNode defaults, ObjectNode existing,
                                        String prefix, List<String> missing, List<String> unknown) {
        defaults.fields().forEachRemaining(field -> {
            String key = field.getKey();
            String path = prefix.isEmpty() ? key : prefix + "." + key;
            JsonNode expected = field.getValue();
            if (!existing.has(key)) {
                missing.add(path);
                existing.set(key, expected.deepCopy());
            } else if (expected.isObject() && existing.get(key).isObject()) {
                compareAndMerge((ObjectNode) expected, (ObjectNode) existing.get(key),
                        path, missing, unknown);
            }
            // Never recurse into arrays: shard routes and world-profile
            // dimension definitions are user-owned, not migration templates.
        });
        existing.fieldNames().forEachRemaining(key -> {
            if (!defaults.has(key)) {
                unknown.add(prefix.isEmpty() ? key : prefix + "." + key);
            }
        });
    }

    public static String compactKeys(List<String> keys) {
        if (keys.isEmpty()) return "none";
        int limit = 15;
        String names = String.join(", ", keys.subList(0, Math.min(keys.size(), limit)));
        return keys.size() > limit ? names + " (and " + (keys.size() - limit) + " more)" : names;
    }
}
