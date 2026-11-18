package com.servermesh.paper.config;

import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

/**
 * Compare an existing Paper config.yml to the matching version's bundled
 * defaults. Emit a separate config.migrated.yml; never overwrite config.yml.
 * Preserves all live values, shard bounds, transport secrets, and custom keys.
 */
public final class PaperConfigMigration {
    public record Audit(List<String> missing, List<String> unknown, Path preview) {
        public Audit {
            missing = List.copyOf(missing);
            unknown = List.copyOf(unknown);
        }
    }

    private PaperConfigMigration() {}

    public static Audit compare(YamlConfiguration live, YamlConfiguration defaults) {
        List<String> missing = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (String path : defaults.getKeys(true)) {
            if (defaults.isConfigurationSection(path)) continue;
            if (!live.contains(path, true)) {
                missing.add(path);
                live.set(path, defaults.get(path));
            }
        }
        for (String path : live.getKeys(true)) {
            if (!defaults.contains(path, true)) {
                unknown.add(path);
            }
        }
        return new Audit(missing, unknown, null);
    }

    public static void audit(JavaPlugin plugin) {
        File original = new File(plugin.getDataFolder(), "config.yml");
        if (!original.isFile()) return;
        try (InputStream stream = plugin.getResource("config.yml")) {
            if (stream == null) {
                plugin.getLogger().warning("config audit skipped: bundled config.yml unavailable");
                return;
            }
            YamlConfiguration packaged = YamlConfiguration.loadConfiguration(
                    new InputStreamReader(stream, StandardCharsets.UTF_8));
            YamlConfiguration live = YamlConfiguration.loadConfiguration(original);
            Audit audit = compare(live, packaged);
            if (!audit.missing().isEmpty()) {
                Path preview = new File(plugin.getDataFolder(), "config.migrated.yml").toPath();
                if (!Files.exists(preview)) {
                    if (Files.getFileStore(original.toPath()).supportsFileAttributeView("posix")) {
                        Files.createFile(preview, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                    } else {
                        Files.createFile(preview);
                    }
                    // Bukkit YAML serialization may reformat comments.
                    // That is acceptable for a preview, not for the live file.
                    live.save(preview.toFile());
                }
                plugin.getLogger().warning("config audit: " + audit.missing().size()
                        + " absent settings inherit bundled defaults; preview="
                        + preview.toAbsolutePath() + " (live config.yml unchanged)");
            }
            if (!audit.unknown().isEmpty()) {
                plugin.getLogger().warning("config audit: " + audit.unknown().size()
                        + " unrecognized YAML paths preserved in preview: "
                        + String.join(", ", audit.unknown().subList(0, Math.min(12, audit.unknown().size()))));
            }
        } catch (Exception e) {
            plugin.getLogger().warning("config audit preview unavailable (running existing config unchanged): " + e.getMessage());
        }
    }
}
