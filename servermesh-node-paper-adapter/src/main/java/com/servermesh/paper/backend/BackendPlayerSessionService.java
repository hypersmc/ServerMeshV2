package com.servermesh.paper.backend;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import com.servermesh.common.blockentity.BlockEntityItemSnapshot;
import com.servermesh.common.player.BackendPlayerInventoryRequest;
import com.servermesh.common.player.BackendPlayerInventoryResponse;
import com.servermesh.common.player.BackendPlayerSessionActivateRequest;
import com.servermesh.common.player.BackendPlayerSessionCloseRequest;
import com.servermesh.common.player.BackendPlayerSessionOpenRequest;
import com.servermesh.common.player.BackendPlayerSessionOpenResponse;
import com.servermesh.common.player.BackendPlayerSessionStatusRequest;
import com.servermesh.common.player.BackendPlayerSessionStatusResponse;
import com.servermesh.common.player.BackendPlayerTeleportRequest;
import com.servermesh.common.player.BackendPlayerStateRequest;
import com.servermesh.common.player.BackendPlayerStateResponse;
import com.servermesh.common.player.PlayerLifecycleSnapshot;
import com.servermesh.common.player.PlayerInventorySnapshot;
import com.servermesh.common.player.PlayerSnapshot;
import com.servermesh.common.protocol.Ack;
import com.servermesh.paper.config.PaperNodeConfig;
import com.servermesh.paper.item.PaperItemStackCodec;
import com.servermesh.paper.player.PaperPlayerAuthorityService;

import net.kyori.adventure.text.Component;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * Creates a genuine Paper/CraftPlayer through a private Minecraft protocol login.
 *
 * The gateway first requests a short-lived ticket. It then connects to Paper with
 * the unguessable synthetic username from that ticket. During pre-login this service
 * replaces the synthetic profile with the real gateway UUID, username, and textures.
 * Paper therefore creates its normal ServerPlayer/CraftPlayer and fires its normal
 * login/join lifecycle while the public client remains connected only to ServerMesh.
 */
public final class BackendPlayerSessionService implements Listener {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] TOKEN_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789".toCharArray();

    private final JavaPlugin plugin;
    private final Supplier<PaperNodeConfig> configSupplier;
    private final PaperPlayerAuthorityService authority;
    private final Map<String, LoginTicket> pendingByLoginUsername = new ConcurrentHashMap<>();
    private final Map<String, LoginTicket> ticketsBySessionId = new ConcurrentHashMap<>();
    private final Map<UUID, LoginTicket> admittedByPlayerId = new ConcurrentHashMap<>();
    private final Map<UUID, ActiveBackendPlayer> activeByPlayerId = new ConcurrentHashMap<>();
    private final AtomicLong inventoryRevision = new AtomicLong();
    private final java.util.Set<Player> pendingInventoryCorrections = ConcurrentHashMap.newKeySet();
    private final PaperPlayerLifecycleCodec lifecycleCodec = new PaperPlayerLifecycleCodec();
    private BukkitTask stateMirrorTask;

    public BackendPlayerSessionService(JavaPlugin plugin,
                                       Supplier<PaperNodeConfig> configSupplier,
                                       PaperPlayerAuthorityService authority) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier");
        this.authority = Objects.requireNonNull(authority, "authority");
    }

    public BackendPlayerSessionOpenResponse open(BackendPlayerSessionOpenRequest request) {
        PaperNodeConfig config = config();
        if (!config.backendPlayerSessionsEnabled) {
            return BackendPlayerSessionOpenResponse.fail("real backend player sessions are disabled", config.shardId,
                    request == null ? null : request.playerId(), request == null ? "" : request.sessionId());
        }
        if (Bukkit.getOnlineMode()) {
            return BackendPlayerSessionOpenResponse.fail(
                    "Paper online-mode must be false on the private ServerMesh backend port; the public gateway still authenticates the real client",
                    config.shardId, request == null ? null : request.playerId(), request == null ? "" : request.sessionId());
        }
        if (request == null || request.playerId() == null || request.snapshot() == null) {
            return BackendPlayerSessionOpenResponse.fail("missing backend player request/player snapshot", config.shardId,
                    request == null ? null : request.playerId(), request == null ? "" : request.sessionId());
        }
        if (request.sessionId().isBlank()) {
            return BackendPlayerSessionOpenResponse.fail("missing backend player session id", config.shardId,
                    request.playerId(), request.sessionId());
        }
        if (!request.playerId().equals(request.snapshot().playerId())) {
            return BackendPlayerSessionOpenResponse.fail("backend player id does not match snapshot", config.shardId,
                    request.playerId(), request.sessionId());
        }
        if (request.standby()) {
            if (!authority.hasPreparedPlayer(request.playerId())) {
                return BackendPlayerSessionOpenResponse.fail("player is not prepared for standby on Paper shard " + config.shardId,
                        config.shardId, request.playerId(), request.sessionId());
            }
        } else if (!authority.hasAuthority(request.playerId())) {
            return BackendPlayerSessionOpenResponse.fail("player is not authoritative on Paper shard " + config.shardId,
                    config.shardId, request.playerId(), request.sessionId());
        }
        if (request.snapshot().authorityShardId() != null
                && !request.snapshot().authorityShardId().isBlank()
                && !config.shardId.equals(request.snapshot().authorityShardId())) {
            return BackendPlayerSessionOpenResponse.fail("snapshot authority belongs to " + request.snapshot().authorityShardId()
                    + ", not " + config.shardId, config.shardId, request.playerId(), request.sessionId());
        }

        long now = System.currentTimeMillis();
        cleanupExpired(now);

        LoginTicket existingTicket = ticketsBySessionId.get(request.sessionId());
        if (existingTicket != null && existingTicket.matches(request.playerId(), request.sessionId())) {
            return existingTicket.response();
        }
        LoginTicket admitted = admittedByPlayerId.get(request.playerId());
        if (admitted != null && admitted.matches(request.playerId(), request.sessionId())) {
            return admitted.response();
        }
        ActiveBackendPlayer active = activeByPlayerId.get(request.playerId());
        if (active != null) {
            if (active.sessionId().equals(request.sessionId())) {
                return active.ticket().response();
            }
            activeByPlayerId.remove(request.playerId(), active);
            authority.setRealBackendPlayerActive(request.playerId(), false);
            if (active.player().isOnline()) {
                active.player().kick(Component.text("ServerMesh replacing stale backend session"));
            }
        }

        // Only the newest unconsumed ticket for a player remains valid.
        ticketsBySessionId.values().stream()
                .filter(ticket -> ticket.playerId().equals(request.playerId()))
                .toList()
                .forEach(this::removePendingTicket);

        String syntheticUsername = allocateSyntheticUsername(config.backendPlayerSyntheticPrefix);
        long expiresAt = now + config.backendPlayerTicketTtlMillis;
        int minecraftPort = config.backendPlayerAdvertisedPort > 0
                ? config.backendPlayerAdvertisedPort
                : Bukkit.getPort();
        BackendPlayerSessionOpenResponse response = BackendPlayerSessionOpenResponse.ok(
                "backend Paper login ticket issued",
                config.shardId,
                config.backendPlayerAdvertisedHost,
                minecraftPort,
                syntheticUsername,
                request.playerId(),
                request.sessionId(),
                expiresAt
        );
        LoginTicket ticket = new LoginTicket(request.playerId(), request.sessionId(), syntheticUsername,
                request.snapshot(), request.inventory(), request.lifecycleState(), request.textureValue(),
                request.textureSignature(), expiresAt, response, request.standby());
        pendingByLoginUsername.put(syntheticUsername.toLowerCase(Locale.ROOT), ticket);
        ticketsBySessionId.put(request.sessionId(), ticket);
        plugin.getLogger().info("Issued real backend player ticket player=" + request.snapshot().username()
                + " uuid=" + request.playerId() + " session=" + request.sessionId()
                + " shard=" + config.shardId + " standby=" + request.standby()
                + " endpoint=" + response.host() + ":" + response.port());
        return response;
    }

    public BackendPlayerSessionStatusResponse status(BackendPlayerSessionStatusRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.playerId() == null) {
            return BackendPlayerSessionStatusResponse.missing("missing player id", config.shardId,
                    request == null ? null : request.playerId(), request == null ? "" : request.sessionId());
        }
        ActiveBackendPlayer active = activeByPlayerId.get(request.playerId());
        if (active == null || (!request.sessionId().isBlank() && !active.sessionId().equals(request.sessionId()))) {
            return BackendPlayerSessionStatusResponse.missing("real backend Paper player is not active",
                    config.shardId, request.playerId(), request.sessionId());
        }
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || player != active.player()) {
            return BackendPlayerSessionStatusResponse.missing(
                    "Bukkit.getPlayer(uuid) did not return the registered backend player session",
                    config.shardId, request.playerId(), request.sessionId());
        }
        Location location = player.getLocation();
        World world = location.getWorld();
        return new BackendPlayerSessionStatusResponse(
                true,
                "Paper exposes a real Bukkit Player",
                config.shardId,
                player.getUniqueId(),
                player.getName(),
                active.sessionId(),
                true,
                true,
                player.getClass().getName(),
                world == null ? "" : world.getName(),
                location.getX(),
                location.getY(),
                location.getZ(),
                active.joinedAtMillis()
        );
    }

    public BackendPlayerInventoryResponse inventory(BackendPlayerInventoryRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.playerId() == null) {
            return BackendPlayerInventoryResponse.fail("missing backend player id", config.shardId,
                    request == null ? null : request.playerId(), request == null ? "" : request.sessionId());
        }
        ActiveBackendPlayer active = activeByPlayerId.get(request.playerId());
        if (active == null || (!request.sessionId().isBlank() && !active.sessionId().equals(request.sessionId()))) {
            return BackendPlayerInventoryResponse.fail("backend Paper player session is not active on " + config.shardId,
                    config.shardId, request.playerId(), request.sessionId());
        }
        if (active.standby().get()) {
            return BackendPlayerInventoryResponse.fail("standby backend Paper player is not the inventory persistence owner on "
                            + config.shardId,
                    config.shardId, request.playerId(), request.sessionId());
        }
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || player != active.player()) {
            return BackendPlayerInventoryResponse.fail("Bukkit.getPlayer(uuid) did not return the requested backend player",
                    config.shardId, request.playerId(), request.sessionId());
        }
        if (request.closeOpenContainer()) {
            // Final handoff capture must resolve Paper's menu/cursor transaction
            // before the inventory epoch is transferred to the target shard.
            player.closeInventory();
            player.updateInventory();
        }
        PlayerInventorySnapshot snapshot = snapshotInventory(player);
        return BackendPlayerInventoryResponse.ok("Paper-owned player inventory exported", config.shardId,
                request.playerId(), active.sessionId(), snapshot);
    }

    public BackendPlayerStateResponse state(BackendPlayerStateRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.playerId() == null) {
            return BackendPlayerStateResponse.fail("missing backend player id", config.shardId,
                    request == null ? null : request.playerId(), request == null ? "" : request.sessionId());
        }
        ActiveBackendPlayer active = activeByPlayerId.get(request.playerId());
        if (active == null || (!request.sessionId().isBlank() && !active.sessionId().equals(request.sessionId()))) {
            return BackendPlayerStateResponse.fail("backend Paper player session is not active on " + config.shardId,
                    config.shardId, request.playerId(), request.sessionId());
        }
        if (active.standby().get()) {
            return BackendPlayerStateResponse.fail("standby backend Paper player is not the lifecycle persistence owner on "
                            + config.shardId,
                    config.shardId, request.playerId(), request.sessionId());
        }
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || player != active.player()) {
            return BackendPlayerStateResponse.fail("Bukkit.getPlayer(uuid) did not return the requested backend player",
                    config.shardId, request.playerId(), request.sessionId());
        }
        PlayerLifecycleSnapshot snapshot = lifecycleCodec.snapshot(player);
        return BackendPlayerStateResponse.ok("Paper-owned player lifecycle state exported", config.shardId,
                request.playerId(), active.sessionId(), snapshot);
    }

    public Ack activate(BackendPlayerSessionActivateRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.playerId() == null || request.snapshot() == null) {
            return Ack.fail("missing backend player activation request/snapshot");
        }
        ActiveBackendPlayer active = activeByPlayerId.get(request.playerId());
        if (active == null || (!request.sessionId().isBlank() && !active.sessionId().equals(request.sessionId()))) {
            return Ack.fail("backend Paper player standby session is not active on " + config.shardId);
        }
        if (!authority.hasAuthority(request.playerId())) {
            return Ack.fail("player is not authoritative on Paper shard " + config.shardId);
        }
        if (request.snapshot().authorityShardId() != null
                && !request.snapshot().authorityShardId().isBlank()
                && !config.shardId.equals(request.snapshot().authorityShardId())) {
            return Ack.fail("activation snapshot authority belongs to " + request.snapshot().authorityShardId()
                    + ", not " + config.shardId);
        }
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || player != active.player()) {
            return Ack.fail("Bukkit.getPlayer(uuid) did not return the standby backend player");
        }
        if (!active.standby().compareAndSet(true, false)) {
            return Ack.ok("backend Paper player session already active on " + config.shardId);
        }
        try {
            applySnapshot(player, request.snapshot());
            PlayerInventorySnapshot activationInventory = request.inventory() != null
                    ? request.inventory() : active.ticket().inventory();
            applyInventorySnapshot(player, activationInventory);
            PlayerLifecycleSnapshot activationState = request.lifecycleState() != null
                    ? request.lifecycleState() : active.ticket().lifecycleState();
            lifecycleCodec.apply(player, activationState);
            player.setInvulnerable(false);
            player.setCollidable(false);
            authority.setRealBackendPlayerActive(request.playerId(), true);
            authority.syncRealBackendPlayer(player);
            // The activation response reaches the gateway before its active-session
            // pointer is committed. Resend the complete Paper-owned inventory one
            // tick later so the newly controlling connection cannot miss the final
            // handoff inventory/cursor correction.
            Bukkit.getScheduler().runTask(plugin, player::updateInventory);
            plugin.getLogger().info("Activated prepared real backend Paper player player=" + player.getName()
                    + " uuid=" + player.getUniqueId() + " session=" + active.sessionId()
                    + " shard=" + config.shardId);
            return Ack.ok("backend Paper player session activated on " + config.shardId);
        } catch (RuntimeException e) {
            active.standby().set(true);
            authority.setRealBackendPlayerActive(request.playerId(), false);
            return Ack.fail("backend Paper player activation failed on " + config.shardId + ": " + rootMessage(e));
        }
    }

    public Ack teleport(BackendPlayerTeleportRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.playerId() == null || request.pose() == null) {
            return Ack.fail("missing backend player teleport request/player/pose");
        }
        ActiveBackendPlayer active = activeByPlayerId.get(request.playerId());
        if (active == null || (!request.sessionId().isBlank() && !active.sessionId().equals(request.sessionId()))) {
            return Ack.fail("backend Paper player session is not active on " + config.shardId);
        }
        if (active.standby().get()) {
            return Ack.fail("standby backend Paper player cannot receive authoritative teleport on " + config.shardId);
        }
        if (!authority.hasAuthority(request.playerId())) {
            return Ack.fail("player is not authoritative on Paper shard " + config.shardId);
        }
        Player player = Bukkit.getPlayer(request.playerId());
        if (player == null || !player.isOnline() || player != active.player()) {
            return Ack.fail("Bukkit.getPlayer(uuid) did not return the requested backend player");
        }
        World world = Bukkit.getWorld(config.worldName);
        if (world == null) {
            return Ack.fail("Paper world not loaded: " + config.worldName);
        }
        boolean teleported = player.teleport(new Location(world,
                request.pose().x(), request.pose().y(), request.pose().z(),
                request.pose().yaw(), request.pose().pitch()));
        if (!teleported) {
            return Ack.fail("Paper rejected authoritative backend player teleport");
        }
        authority.syncRealBackendPlayer(player);
        plugin.getLogger().info("Teleported active real backend Paper player player=" + player.getName()
                + " uuid=" + player.getUniqueId() + " session=" + active.sessionId()
                + " shard=" + config.shardId + " reason=" + request.reason()
                + " target=" + request.pose().x() + "," + request.pose().y() + "," + request.pose().z());
        return Ack.ok("backend Paper player teleported on " + config.shardId);
    }

    public Ack close(BackendPlayerSessionCloseRequest request) {
        PaperNodeConfig config = config();
        if (request == null || request.playerId() == null) {
            return Ack.fail("missing backend player id");
        }
        LoginTicket pending = ticketsBySessionId.get(request.sessionId());
        if (pending != null && pending.playerId().equals(request.playerId())) {
            removePendingTicket(pending);
        }
        admittedByPlayerId.computeIfPresent(request.playerId(), (ignored, ticket) ->
                request.sessionId().isBlank() || ticket.sessionId().equals(request.sessionId()) ? null : ticket);

        ActiveBackendPlayer active = activeByPlayerId.get(request.playerId());
        if (active == null || (!request.sessionId().isBlank() && !active.sessionId().equals(request.sessionId()))) {
            return Ack.ok("backend Paper player session already closed on " + config.shardId);
        }
        boolean standby = active.standby().get();
        Player player = Bukkit.getPlayer(request.playerId());
        if (player != null && player.isOnline()) {
            player.kick(Component.text("ServerMesh backend session closed: " + request.reason()));
        }
        activeByPlayerId.remove(request.playerId(), active);
        authority.setRealBackendPlayerActive(request.playerId(), false);
        if (standby) authority.cancelPreparedPlayer(request.playerId());
        return Ack.ok("backend Paper player session closed on " + config.shardId);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onAsyncPreLogin(AsyncPlayerPreLoginEvent event) {
        PaperNodeConfig config = config();
        String suppliedName = event.getName();
        String normalized = suppliedName == null ? "" : suppliedName.toLowerCase(Locale.ROOT);
        LoginTicket ticket = pendingByLoginUsername.remove(normalized);
        if (ticket == null) {
            boolean synthetic = !normalized.isBlank()
                    && normalized.startsWith(config.backendPlayerSyntheticPrefix.toLowerCase(Locale.ROOT));
            if (BackendTicketAdmission.rejectMissingTicket(config.backendPlayerSessionsEnabled, synthetic)) {
                // Paper intentionally runs in offline mode for the gateway's private
                // synthetic player sessions. Never allow a non-ticketed public player
                // through that listener when backend sessions are enabled.
                event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                        Component.text("ServerMesh private Paper backend: valid gateway login ticket required"));
                plugin.getLogger().warning("Rejected non-ticketed direct Paper login (shard="
                        + config.shardId + ", synthetic=" + synthetic + ")");
            }
            return;
        }
        ticketsBySessionId.remove(ticket.sessionId(), ticket);
        if (ticket.expiresAtMillis() < System.currentTimeMillis()) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                    Component.text("Expired ServerMesh backend login ticket"));
            return;
        }
        try {
            PlayerProfile profile = Bukkit.createProfileExact(ticket.playerId(), ticket.snapshot().username());
            if (!ticket.textureValue().isBlank()) {
                profile.setProperty(new ProfileProperty("textures", ticket.textureValue(),
                        ticket.textureSignature().isBlank() ? null : ticket.textureSignature()));
            }
            event.setPlayerProfile(profile);
            admittedByPlayerId.put(ticket.playerId(), ticket);
        } catch (RuntimeException e) {
            event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                    Component.text("ServerMesh backend identity setup failed: " + e.getMessage()));
            plugin.getLogger().severe("Backend player profile replacement failed for " + ticket.playerId() + ": " + e.getMessage());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCreativeInventoryChanged(InventoryCreativeEvent event) {
        if (event.getWhoClicked() instanceof Player player) scheduleInventoryCorrection(player);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryClicked(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player) scheduleInventoryCorrection(player);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryDragged(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player) scheduleInventoryCorrection(player);
    }

    private void scheduleInventoryCorrection(Player player) {
        // Paper may accept a predicted click without sending a slot or cursor
        // correction. The public client already predicted it, but Gateway's
        // inventory shadow did not. Send the settled authoritative menu state
        // after the event, never mutate the inventory from an event callback.
        if (!isControllingBackendPlayer(player.getUniqueId())) return;
        ActiveBackendPlayer active = activeByPlayerId.get(player.getUniqueId());
        if (active == null || active.player() != player || !pendingInventoryCorrections.add(player)) return;
        Bukkit.getScheduler().runTask(plugin, () -> {
            pendingInventoryCorrections.remove(player);
            if (activeByPlayerId.get(player.getUniqueId()) == active
                    && player.isOnline() && isControllingBackendPlayer(player.getUniqueId())) {
                player.updateInventory();
            }
        });
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        LoginTicket ticket = admittedByPlayerId.remove(player.getUniqueId());
        if (ticket == null) {
            // Defense in depth if another plugin changed an AsyncPreLogin result:
            // do not let a direct offline-mode login survive PlayerJoinEvent.
            if (BackendTicketAdmission.rejectJoinWithoutAdmission(config().backendPlayerSessionsEnabled)) {
                player.kick(Component.text("ServerMesh private Paper backend: missing gateway admission"));
            }
            return;
        }
        if (config().backendPlayerHideJoinQuitMessages) {
            event.joinMessage(null);
        }
        if (!ticket.playerId().equals(player.getUniqueId())
                || !ticket.snapshot().username().equals(player.getName())) {
            plugin.getLogger().severe("Backend player identity mismatch after Paper login: expected="
                    + ticket.playerId() + "/" + ticket.snapshot().username() + " actual="
                    + player.getUniqueId() + "/" + player.getName());
            player.kick(Component.text("ServerMesh backend identity mismatch"));
            return;
        }
        try {
            applySnapshot(player, ticket.snapshot());
            applyInventorySnapshot(player, ticket.inventory());
            lifecycleCodec.apply(player, ticket.lifecycleState());
            ActiveBackendPlayer active = new ActiveBackendPlayer(ticket.sessionId(), ticket.syntheticUsername(),
                    System.currentTimeMillis(), ticket, player, new AtomicBoolean(ticket.standby()));
            activeByPlayerId.put(player.getUniqueId(), active);
            if (ticket.standby()) {
                player.setInvulnerable(true);
                player.setCollidable(false);
                authority.setRealBackendPlayerActive(player.getUniqueId(), false);
            } else {
                player.setInvulnerable(false);
                authority.setRealBackendPlayerActive(player.getUniqueId(), true);
                authority.syncRealBackendPlayer(player);
            }
            plugin.getLogger().info("Real backend Paper player joined player=" + player.getName()
                    + " uuid=" + player.getUniqueId() + " session=" + ticket.sessionId()
                    + " standby=" + ticket.standby()
                    + " bukkitClass=" + player.getClass().getName()
                    + " Bukkit.getPlayer=" + (Bukkit.getPlayer(player.getUniqueId()) == player));
        } catch (RuntimeException e) {
            activeByPlayerId.remove(player.getUniqueId());
            authority.setRealBackendPlayerActive(player.getUniqueId(), false);
            plugin.getLogger().severe("Failed to initialize real backend Paper player " + player.getUniqueId()
                    + " session=" + ticket.sessionId() + ": " + rootMessage(e));
            player.kick(Component.text("ServerMesh backend player initialization failed: " + rootMessage(e)));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void suppressBackendJoinMessage(PlayerJoinEvent event) {
        if (config().backendPlayerHideJoinQuitMessages && isBackendPlayer(event.getPlayer().getUniqueId())) {
            event.joinMessage(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onQuit(PlayerQuitEvent event) {
        pendingInventoryCorrections.remove(event.getPlayer());
        ActiveBackendPlayer active = activeByPlayerId.get(event.getPlayer().getUniqueId());
        if (active == null || active.player() != event.getPlayer()
                || !activeByPlayerId.remove(event.getPlayer().getUniqueId(), active)) {
            return;
        }
        authority.setRealBackendPlayerActive(event.getPlayer().getUniqueId(), false);
        if (active.standby().get()) authority.cancelPreparedPlayer(event.getPlayer().getUniqueId());
        if (config().backendPlayerHideJoinQuitMessages) {
            event.quitMessage(null);
        }
        plugin.getLogger().info("Real backend Paper player left player=" + event.getPlayer().getName()
                + " uuid=" + event.getPlayer().getUniqueId() + " session=" + active.sessionId());
    }

    public void startStateMirror() {
        if (stateMirrorTask != null) return;
        stateMirrorTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (ActiveBackendPlayer active : activeByPlayerId.values()) {
                Player player = active.player();
                if (player != null && player.isOnline() && !active.standby().get()) {
                    authority.syncRealBackendPlayer(player);
                }
            }
        }, 1L, 1L);
    }

    public void cleanupExpired() {
        cleanupExpired(System.currentTimeMillis());
    }

    public void shutdown() {
        if (stateMirrorTask != null) {
            stateMirrorTask.cancel();
            stateMirrorTask = null;
        }
        for (Map.Entry<UUID, ActiveBackendPlayer> entry : activeByPlayerId.entrySet()) {
            authority.setRealBackendPlayerActive(entry.getKey(), false);
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && player.isOnline()) {
                player.kick(Component.text("ServerMesh Paper adapter shutting down"));
            }
        }
        activeByPlayerId.clear();
        pendingInventoryCorrections.clear();
        admittedByPlayerId.clear();
        pendingByLoginUsername.clear();
        ticketsBySessionId.clear();
    }

    public int pendingTicketCount() {
        return pendingByLoginUsername.size();
    }

    public int admittedCount() {
        return admittedByPlayerId.size();
    }

    public int activeCount() {
        return activeByPlayerId.size();
    }

    public int standbyCount() {
        return (int) activeByPlayerId.values().stream()
                .filter(active -> active.standby().get())
                .count();
    }

    public int controllingCount() {
        return activeCount() - standbyCount();
    }

    public boolean isControllingBackendPlayer(UUID playerId) {
        ActiveBackendPlayer active = playerId == null ? null : activeByPlayerId.get(playerId);
        return active != null && !active.standby().get() && active.player().isOnline()
                && Bukkit.getPlayer(playerId) == active.player() && authority.hasAuthority(playerId);
    }

    public boolean isBackendPlayer(UUID playerId) {
        return playerId != null && activeByPlayerId.containsKey(playerId);
    }

    private void cleanupExpired(long now) {
        ticketsBySessionId.values().stream()
                .filter(ticket -> ticket.expiresAtMillis() < now)
                .toList()
                .forEach(this::removePendingTicket);
        admittedByPlayerId.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis() + 30000L < now);
    }

    private void removePendingTicket(LoginTicket ticket) {
        if (ticket == null) return;
        ticketsBySessionId.remove(ticket.sessionId(), ticket);
        pendingByLoginUsername.remove(ticket.syntheticUsername().toLowerCase(Locale.ROOT), ticket);
    }

    private String allocateSyntheticUsername(String prefix) {
        String normalizedPrefix = prefix == null || prefix.isBlank() ? "SM" : prefix;
        int tokenLength = Math.max(1, 16 - normalizedPrefix.length());
        for (int attempt = 0; attempt < 32; attempt++) {
            StringBuilder builder = new StringBuilder(16).append(normalizedPrefix);
            for (int i = 0; i < tokenLength; i++) {
                builder.append(TOKEN_ALPHABET[RANDOM.nextInt(TOKEN_ALPHABET.length)]);
            }
            String candidate = builder.toString();
            if (!pendingByLoginUsername.containsKey(candidate.toLowerCase(Locale.ROOT))) {
                return candidate;
            }
        }
        throw new IllegalStateException("unable to allocate unique backend login username");
    }

    private void applySnapshot(Player player, PlayerSnapshot snapshot) {
        PaperNodeConfig config = config();
        World world = Bukkit.getWorld(config.worldName);
        if (world == null) {
            throw new IllegalStateException("Paper world not loaded: " + config.worldName);
        }
        // A player loaded from shard-local data can still carry a dead/zero-health
        // state while a mesh respawn target is being prepared. Bootstrap the
        // snapshot health before teleporting so Paper does not reject the spawn
        // move solely because the newly joined CraftPlayer is still marked dead.
        double maxHealth = Math.max(1.0D, player.getMaxHealth());
        double snapshotHealth = Math.max(0.0001D, Math.min(maxHealth, snapshot.health()));
        player.setHealth(snapshotHealth);
        boolean teleported = player.teleport(new Location(world,
                snapshot.pose().x(), snapshot.pose().y(), snapshot.pose().z(),
                snapshot.pose().yaw(), snapshot.pose().pitch()));
        if (!teleported) {
            throw new IllegalStateException("Paper rejected backend player spawn teleport");
        }
        player.setGameMode(parseGameMode(snapshot.gameMode()));
        player.setFoodLevel(Math.max(0, Math.min(20, snapshot.food())));
        player.setSaturation(Math.max(0.0F, Math.min(20.0F, snapshot.saturation())));
        player.setAbsorptionAmount(Math.max(0.0D, snapshot.absorption()));
        player.setLevel(Math.max(0, snapshot.experienceLevel()));
        player.setExp(Math.max(0.0F, Math.min(1.0F, snapshot.experienceProgress())));
        player.setAllowFlight(snapshot.allowFlying());
        player.setFlying(snapshot.allowFlying() && snapshot.flying());
        player.setCollidable(false);
        player.setHealth(snapshotHealth);
    }


    private PlayerInventorySnapshot snapshotInventory(Player player) {
        PlayerInventory inventory = player.getInventory();
        List<BlockEntityItemSnapshot> items = new ArrayList<>();
        for (int slot = 0; slot <= 40; slot++) {
            ItemStack item = playerInventoryItem(inventory, slot);
            BlockEntityItemSnapshot snapshot = PaperItemStackCodec.itemSnapshotForStack(slot, item, null);
            if (snapshot != null) items.add(snapshot);
        }
        BlockEntityItemSnapshot cursor = PaperItemStackCodec.itemSnapshotForStack(-1, player.getItemOnCursor(), null);
        return new PlayerInventorySnapshot(items, cursor, inventory.getHeldItemSlot(),
                inventoryRevision.incrementAndGet(), System.currentTimeMillis());
    }

    private static ItemStack playerInventoryItem(PlayerInventory inventory, int slot) {
        return switch (slot) {
            case 36 -> inventory.getBoots();
            case 37 -> inventory.getLeggings();
            case 38 -> inventory.getChestplate();
            case 39 -> inventory.getHelmet();
            case 40 -> inventory.getItemInOffHand();
            default -> inventory.getItem(slot);
        };
    }

    private void applyInventorySnapshot(Player player, PlayerInventorySnapshot snapshot) {
        if (snapshot == null) return;
        PlayerInventory inventory = player.getInventory();
        inventory.clear();
        inventory.setArmorContents(new ItemStack[4]);
        inventory.setItemInOffHand(new ItemStack(Material.AIR));
        for (BlockEntityItemSnapshot item : snapshot.items()) {
            if (item == null || item.slot() < 0 || item.slot() > 40) continue;
            ItemStack stack = PaperItemStackCodec.itemStackFromMeshPayload(
                    item.item(), item.amount(), item.itemStackData(), item.itemData());
            switch (item.slot()) {
                case 36 -> inventory.setBoots(stack);
                case 37 -> inventory.setLeggings(stack);
                case 38 -> inventory.setChestplate(stack);
                case 39 -> inventory.setHelmet(stack);
                case 40 -> inventory.setItemInOffHand(stack);
                default -> inventory.setItem(item.slot(), stack);
            }
        }
        BlockEntityItemSnapshot cursor = snapshot.cursorItem();
        ItemStack cursorStack = cursor == null ? null : PaperItemStackCodec.itemStackFromMeshPayload(
                cursor.item(), cursor.amount(), cursor.itemStackData(), cursor.itemData());
        player.setItemOnCursor(cursorStack == null ? new ItemStack(Material.AIR) : cursorStack);
        inventory.setHeldItemSlot(snapshot.selectedHotbarSlot());
        player.updateInventory();
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    private static GameMode parseGameMode(String value) {
        if (value == null || value.isBlank()) return GameMode.SURVIVAL;
        try {
            return GameMode.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return GameMode.SURVIVAL;
        }
    }

    private PaperNodeConfig config() {
        return configSupplier.get();
    }

    private record LoginTicket(
            UUID playerId,
            String sessionId,
            String syntheticUsername,
            PlayerSnapshot snapshot,
            PlayerInventorySnapshot inventory,
            PlayerLifecycleSnapshot lifecycleState,
            String textureValue,
            String textureSignature,
            long expiresAtMillis,
            BackendPlayerSessionOpenResponse response,
            boolean standby
    ) {
        private boolean matches(UUID expectedPlayerId, String expectedSessionId) {
            return playerId.equals(expectedPlayerId) && sessionId.equals(expectedSessionId);
        }
    }

    private record ActiveBackendPlayer(
            String sessionId,
            String syntheticUsername,
            long joinedAtMillis,
            LoginTicket ticket,
            Player player,
            AtomicBoolean standby
    ) {}
}
