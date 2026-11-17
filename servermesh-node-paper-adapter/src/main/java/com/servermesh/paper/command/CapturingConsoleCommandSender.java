package com.servermesh.paper.command;

import com.servermesh.common.player.PlayerCommandOutput;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.permissions.PermissibleBase;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Temporary console-authority sender that captures synchronous command output for the gateway player.
 *
 * <p>This is deliberately not a Bukkit Player. It keeps the v0.1 command allowlist model while making
 * console-proxy commands useful until real backend player sessions replace it.</p>
 */
public final class CapturingConsoleCommandSender implements CommandSender, AutoCloseable {
    private static final GsonComponentSerializer JSON = GsonComponentSerializer.gson();
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();
    private static final int MAX_MESSAGES = 256;
    private static final int MAX_FALLBACK_CHARS = 8192;

    private final String senderName;
    private final List<PlayerCommandOutput> output = new ArrayList<>();
    private final PermissibleBase permissions = new PermissibleBase(this);
    private final Spigot spigot = new CapturingSpigot();
    private boolean truncated;

    public CapturingConsoleCommandSender(String username) {
        String cleaned = username == null ? "" : username.trim();
        this.senderName = cleaned.isEmpty() ? "ServerMesh" : cleaned;
    }

    @Override
    public void sendMessage(@NotNull String message) {
        captureLegacy(message);
    }

    @Override
    public void sendMessage(@NotNull String... messages) {
        for (String message : messages) {
            captureLegacy(message);
        }
    }

    @Override
    @Deprecated
    public void sendMessage(@Nullable UUID sender, @NotNull String message) {
        captureLegacy(message);
    }

    @Override
    @Deprecated
    public void sendMessage(@Nullable UUID sender, @NotNull String... messages) {
        sendMessage(messages);
    }

    @Override
    public void sendMessage(@NotNull Component message) {
        capture(message, LEGACY.serialize(message));
    }

    @Override
    public @NotNull Server getServer() {
        return Bukkit.getServer();
    }

    @Override
    public @NotNull String getName() {
        return senderName;
    }

    @Override
    public @NotNull Component name() {
        return Component.text(senderName);
    }

    @Override
    public @NotNull Spigot spigot() {
        return spigot;
    }

    @Override
    public boolean isOp() {
        return true;
    }

    @Override
    public void setOp(boolean value) {
        if (!value) {
            throw new UnsupportedOperationException("ServerMesh console proxy is always operator-backed");
        }
    }

    @Override
    public boolean isPermissionSet(@NotNull String name) {
        return permissions.isPermissionSet(name);
    }

    @Override
    public boolean isPermissionSet(@NotNull Permission permission) {
        return permissions.isPermissionSet(permission);
    }

    @Override
    public boolean hasPermission(@NotNull String name) {
        return permissions.hasPermission(name);
    }

    @Override
    public boolean hasPermission(@NotNull Permission permission) {
        return permissions.hasPermission(permission);
    }

    @Override
    public @NotNull PermissionAttachment addAttachment(@NotNull Plugin plugin,
                                                        @NotNull String name,
                                                        boolean value) {
        return permissions.addAttachment(plugin, name, value);
    }

    @Override
    public @NotNull PermissionAttachment addAttachment(@NotNull Plugin plugin) {
        return permissions.addAttachment(plugin);
    }

    @Override
    public @Nullable PermissionAttachment addAttachment(@NotNull Plugin plugin,
                                                         @NotNull String name,
                                                         boolean value,
                                                         int ticks) {
        return permissions.addAttachment(plugin, name, value, ticks);
    }

    @Override
    public @Nullable PermissionAttachment addAttachment(@NotNull Plugin plugin, int ticks) {
        return permissions.addAttachment(plugin, ticks);
    }

    @Override
    public void removeAttachment(@NotNull PermissionAttachment attachment) {
        permissions.removeAttachment(attachment);
    }

    @Override
    public void recalculatePermissions() {
        permissions.recalculatePermissions();
    }

    @Override
    public @NotNull Set<PermissionAttachmentInfo> getEffectivePermissions() {
        return permissions.getEffectivePermissions();
    }

    public List<PlayerCommandOutput> outputSnapshot() {
        List<PlayerCommandOutput> snapshot = new ArrayList<>(output);
        if (truncated) {
            while (snapshot.size() >= MAX_MESSAGES) {
                snapshot.remove(snapshot.size() - 1);
            }
            Component warning = Component.text("[ServerMesh] Command output was truncated after " + MAX_MESSAGES + " messages.");
            snapshot.add(new PlayerCommandOutput(JSON.serialize(warning), LEGACY.serialize(warning)));
        }
        return List.copyOf(snapshot);
    }

    private void captureLegacy(String message) {
        String fallback = message == null ? "" : message;
        capture(LEGACY.deserialize(fallback), fallback);
    }

    private void capture(Component component, String fallback) {
        if (output.size() >= MAX_MESSAGES) {
            truncated = true;
            return;
        }
        String safeFallback = fallback == null ? "" : fallback;
        if (safeFallback.length() > MAX_FALLBACK_CHARS) {
            safeFallback = safeFallback.substring(0, MAX_FALLBACK_CHARS) + "…";
        }
        String json;
        try {
            json = JSON.serialize(component == null ? Component.empty() : component);
        } catch (RuntimeException ignored) {
            json = "";
        }
        output.add(new PlayerCommandOutput(json, safeFallback));
    }

    @Override
    public void close() {
        permissions.clearPermissions();
    }

    private final class CapturingSpigot extends Spigot {
        @Override
        @Deprecated
        public void sendMessage(@NotNull net.md_5.bungee.api.chat.BaseComponent component) {
            captureLegacy(component.toLegacyText());
        }

        @Override
        @Deprecated
        public void sendMessage(@NotNull net.md_5.bungee.api.chat.BaseComponent... components) {
            captureLegacy(new net.md_5.bungee.api.chat.TextComponent(components).toLegacyText());
        }

        @Override
        @Deprecated
        public void sendMessage(@Nullable UUID sender,
                                @NotNull net.md_5.bungee.api.chat.BaseComponent component) {
            sendMessage(component);
        }

        @Override
        @Deprecated
        public void sendMessage(@Nullable UUID sender,
                                @NotNull net.md_5.bungee.api.chat.BaseComponent... components) {
            sendMessage(components);
        }
    }
}
