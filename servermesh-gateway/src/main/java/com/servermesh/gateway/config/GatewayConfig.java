package com.servermesh.gateway.config;

import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.MeshDimension;

import java.util.ArrayList;
import java.util.List;

public final class GatewayConfig {
    public String listenHost = "0.0.0.0";
    public int listenPort = 25565;

    /**
     * "mojang" (default): authenticated Minecraft Java accounts, with online-mode
     * encryption and Mojang session server validation before any Player is created.
     * "offline-local": unverified developer sessions, only when listening on loopback.
     * Paper private backends remain online-mode=false and require admission tickets.
     */
    public String playerAuthenticationMode = "mojang";
    public double spawnX = -8.5;
    public double spawnY = 82.0;
    public double spawnZ = 0.5;
    public float spawnYaw = 90.0f;
    public float spawnPitch = 0.0f;

    /** Default mesh dimension for players unless a portal/dimension transfer changes it. */
    public String defaultDimension = MeshDimension.OVERWORLD;

    /** Dimension used for the configured spawn coordinates. */
    public String spawnDimension = MeshDimension.OVERWORLD;

    /** Expected loaded-world identity. Disabled until all shards have been audited and configured. */
    public WorldProfileSettings worldProfile = new WorldProfileSettings();

    /** One fixed Paper environment source per mesh dimension; first configured route by default. */
    public boolean worldEnvironmentSyncEnabled = true;
    public java.util.Map<String, String> worldEnvironmentLeaders = new java.util.LinkedHashMap<>();

    /** Strict internal mTLS request/reply; HTTP fallback is no longer supported. */
    public String nodeTransport = "tcp-only";

    /** Automatically provision container-local CA and shard enrollment tokens, no host access. */
    public boolean autoMeshCertificates = true;

    /** Experimental v1 native TCP binary chunk transfers over a dedicated data socket on port 25700. */
    public boolean chunkSnapshotBinaryTransportEnabled = true;

    /** Optional in automatic mTLS mode: each shard uses its enrollment token as native HMAC key.
     * With external/manually managed TLS certificates, configure a random 32+ character
     * value and use the exact same value on all Paper nativeChunkTransport settings. */
    public String nativeChunkTransportSharedSecret = "";

    /** Per-chunk native data request timeout. */
    public long nativeChunkTransportTimeoutMillis = 8000L;

    /** Opt-in window/teleport/native chunk saturation diagnostics; no transport behavior changes. */
    public boolean chunkStreamDiagnosticsEnabled = false;

    /** Create one private Minecraft protocol session to the authoritative Paper shard for each gateway player. */
    public boolean backendPlayerSessionsEnabled = true;
    /** Relay the active real Paper session's clock and weather instead of Gateway's clock. */
    public boolean backendPlayerEnvironmentRelayEnabled = true;

    /** Route IDs that provide the v0.2.x private Paper player endpoint. Empty means try every shard. */
    public List<String> backendPlayerSessionShardIds = new ArrayList<>();

    /** Route non-gateway commands through the real backend Bukkit Player once that session is ready. */
    public boolean backendPlayerCommandRoutingEnabled = true;

    /** Relay Paper system-chat components from the private backend session to the real gateway client. */
    public boolean backendPlayerForwardSystemChat = true;

    /** Relay Paper-owned inventory screens and route client container actions back to Paper. */
    public boolean backendPlayerContainerRelayEnabled = true;

    /** Keep menu ownership briefly after a client close so Paper can send final inventory corrections. */
    public long backendPlayerContainerCloseSettleMillis = 250L;

    /** Make the active real Paper player authoritative for hotbar, inventory, armor, offhand, cursor, and selected slot. */
    public boolean backendPlayerInventoryAuthorityEnabled = true;

    /** Require a fresh source-shard inventory export at handoff when one is available. */
    public boolean backendPlayerInventoryTransferEnabled = true;

    /** Relay Paper-owned XP, effects, attributes, cooldowns, and lifecycle packets to the public client. */
    public boolean backendPlayerLifecycleAuthorityEnabled = true;

    /** Transfer a fresh exact Paper lifecycle snapshot during prepared Paper-to-Paper handoff. */
    public boolean backendPlayerLifecycleTransferEnabled = true;

    /** Maximum time allowed for ticket creation and initial backend connection readiness. */
    public long backendPlayerConnectTimeoutMillis = 10000L;

    /** Delay before asking Paper to prove Bukkit.getPlayer(uuid) resolves the newly joined backend player. */
    public long backendPlayerStatusVerifyDelayMillis = 500L;

    /** Delay before retrying a backend session that disconnected unexpectedly while authority remains online. */
    public long backendPlayerReconnectDelayMillis = 1500L;

    /** Hold frontend movement while applying a Paper/plugin teleport so stale coordinates are not sent back to Paper. */
    public long backendPlayerTeleportMovementHoldMillis = 2500L;

    /** Frontend movement within this distance of the Paper teleport target releases the movement barrier. */
    public double backendPlayerTeleportAcceptToleranceBlocks = 1.25D;

    /** Open a verified standby CraftPlayer this many blocks ahead of the current movement direction. */
    public double backendPlayerStandbyPreconnectDistanceBlocks = 18.0D;

    /** Close an unused standby after it has not been the projected target for this long. */
    public long backendPlayerStandbyIdleTimeoutMillis = 5000L;

    /** Keep a prepared standby while the frontend remains within this distance of its target bounds. */
    public double backendPlayerStandbyReleaseDistanceBlocks = 36.0D;

    /** Minimum horizontal movement used to predict a target shard and avoid idle border churn. */
    public double backendPlayerStandbyPredictionMinMovementBlocks = 0.02D;

    /** Small grace after activation where Paper's activation teleport is acknowledged without re-teleporting the frontend. */
    public long backendPlayerHandoffActivationSettleMillis = 250L;

    /** Enable the first persistent shard transport. This currently carries HELLO/STATUS/liveness. */
    public boolean persistentTransportEnabled = true;

    /** Listen address for shard -> gateway persistent transport connections. */
    public String persistentTransportHost = "0.0.0.0";

    /** Listen port for shard -> gateway persistent transport connections. */
    public int persistentTransportPort = 25700;

    /** If true, health uses fresh persistent STATUS messages before falling back to HTTP. */
    public boolean persistentTransportPreferredForHealth = true;

    /** Allow HTTP /health as a fallback until all node implementations use persistent status. */
    public boolean persistentTransportHealthFallbackToHttp = false;

    /** Maximum age of a persistent STATUS message before the shard is considered unhealthy. */
    public long persistentTransportHeartbeatTimeoutMillis = 3000L;

    /** Enable request/reply over the persistent shard transport for small gameplay/control operations. */
    public boolean persistentTransportRequestReplyEnabled = true;

    /** Per-request timeout for persistent request/reply operations. */
    public long persistentTransportRequestTimeoutMillis = 1500L;

    /** Fall back to HTTP if a persistent request fails or times out. Keep true while migrating. */
    public boolean persistentTransportRequestReplyFallbackToHttp = false;

    /** Optional: route frequent /entities/near and /players/near polling through persistent request/reply. */
    public boolean persistentTransportUseForStreamingQueries = true;

    /** Opt in to sending chunk prewarm requests on persistent control TCP instead of HTTP. */
    public boolean persistentTransportUseForPrewarm = true;

    /** Opt in to block mutation request/reply over control TCP (large snapshot reply).
     * An ambiguous TCP mutation is never automatically retried over HTTP. */
    public boolean persistentTransportUseForBlockMutations = true;

    /** Give a large authoritative mutation snapshot more time than small controls. */
    public long persistentTransportBlockMutationTimeoutMillis = 8000L;

    /** Apply Paper/plugin-originated live block deltas pushed over the persistent transport. */
    public boolean paperLiveBlockBridgeEnabled = true;

    /** Log every live block delta applied by the gateway. Useful for testing plugin/world-originated changes. */
    public boolean paperLiveBlockBridgeDebug = false;
    /** Permit per-player opt-in visual ownership diagnostics. */
    public boolean shardBorderDebug = true;

    /** Apply Paper/native entity deltas pushed over the persistent transport. */
    public boolean paperEntityDeltaBridgeEnabled = true;

    /** Log every pushed Paper entity delta applied by the gateway. */
    public boolean paperEntityDeltaBridgeDebug = false;

    /** Log gateway-side mesh entity spawn/despawn lifecycle. Disabled by default to avoid idle Paper mob spam. */
    public boolean meshEntityLifecycleDebug = false;

    /** Temporary beacon trace logging while debugging the dedicated beacon confirm contract. */
    public boolean beaconWorkstationDebug = false;

    /** Temporary stonecutter trace logging while debugging recipe-button/output selection. */
    public boolean stonecutterWorkstationDebug = false;

    /** Deduplicate repeated main/off-hand block-use packets for doors/buttons/levers/etc. */
    public long blockInteractionDedupMillis = 350L;

    /** Coalesce paired Paper door half deltas briefly so the client receives one atomic door state. */
    public long paperDoorDeltaCoalesceMillis = 75L;


    /** Default game mode for players without a persisted state: survival, creative, adventure, or spectator. */
    public String defaultGameMode = "creative";

    /** Persist each player's last gateway position so restarts do not send them back to spawn. */
    public boolean playerLocationPersistenceEnabled = true;

    /** File path used by the gateway for last-known player locations. */
    public String playerLocationPersistenceFile = "servermesh-player-locations.json";

    /** Minimum time between automatic location saves while a player is moving. */
    public long playerLocationSaveIntervalMillis = 5000L;

    /** If true, first spawn restores the persisted player position instead of config spawn. */
    public boolean restorePersistedPlayerLocation = true;

    /** Hold a reconnecting player safely when the shard owning the persisted position is not ONLINE yet. */
    public boolean safeJoinWhenPersistedShardUnavailable = true;

    /** How often the safe-join guard rechecks held players and target shard readiness. */
    public long safeJoinCheckIntervalMillis = 250L;

    /**
     * Short direct health timeout used only before the client enters play state. Keep this small:
     * Minestom cannot finish first spawn until configuration listeners return.
     */
    public long safeJoinConfigurationProbeTimeoutMillis = 200L;

    /** Minimum holding-world preload radius. The effective radius is never below Minestom's server chunk view distance. */
    public int authorityHoldPreloadRadiusChunks = 1;

    /** Emit an explicit slow-first-spawn warning when configuration-to-play exceeds this duration. */
    public long authorityHoldFirstSpawnWarningMillis = 2000L;

    /** Maximum time to wait for one authoritative center-chunk snapshot/rewrite attempt. */
    public long safeJoinChunkReadyTimeoutMillis = 5000L;

    /**
     * Legacy compatibility key. Authority holds no longer time out to another spawn because that
     * would discard the exact protected position. Retained only so older configs still deserialize.
     */
    @Deprecated
    public long safeJoinFallbackTimeoutMillis = 0L;

    /** Legacy compatibility key; ignored. Exact-position authority holds never fall back to spawn. */
    @Deprecated
    public boolean safeJoinFallbackToSpawn = false;

    /** Minimum interval between waiting-status messages sent to a held player. */
    public long safeJoinStatusIntervalMillis = 1000L;

    /** Centered mesh connection/recovery status instead of routine chat and action-bar diagnostics. */
    public boolean playerStatusTitlesEnabled = true;

    /** Center-plus-neighbor chunk radius that must be authoritative before an unavailable-authority hold releases. */
    public int authorityUnavailableHoldCollisionRadiusChunks = 1;

    /** Directory where guided one-world validation reports are saved as text and JSON. */
    public String coreTestReportDirectory = "test-reports";

    /** Number of timestamped core reports retained per player. Zero keeps all reports. */
    public int coreTestReportKeepPerPlayer = 20;

    /**
     * If true, persisted files can restore a player's previous game mode.
     * Keep false by default so defaultGameMode remains authoritative for new sessions,
     * even when the location persistence file contains older survival/creative values.
     */
    public boolean restorePersistedPlayerGameMode = false;

    /**
     * Lets servermesh-player-locations.json act as a lightweight per-player override file for
     * deliberate admin tests such as adventure/spectator without restoring stale auto-saved survival.
     */
    public boolean allowPlayerFileGameModeOverrides = true;

    /** Radius loaded around the player by the gateway. This is the client-side streaming window. */
    public int streamRadiusChunks = 8;

    /** Radius sent to nearby shards to warm data before it is requested by chunk generation. */
    public int prewarmRadiusChunks = 10;

    /** How often the gateway probes shard /health endpoints. */
    public long shardHealthIntervalMillis = 1000L;

    /** Per-shard health request timeout. Paper chunk/world work can briefly delay responses. */
    public long shardHealthTimeoutMillis = 1500L;

    /** Consecutive failed /health probes required before an ONLINE shard is considered offline. */
    public int shardHealthFailureThreshold = 3;

    /** Consecutive successful /health probes required before an UNKNOWN shard is considered initially online. */
    public int shardInitialOnlineSuccessThreshold = 1;

    /**
     * After an offline shard answers /health again, keep it unavailable for a short settle window.
     * This prevents authority and chunk reloads from happening while the process is still booting.
     */
    public long shardRecoverySettleMillis = 2000L;

    /** If true, the gateway blocks movement into regions whose owning shard is offline or recovering. */
    public boolean blockMovementIntoOfflineShards = true;

    /** Freeze players whose authoritative shard goes offline instead of trying an unsafe emergency transfer. */
    public boolean freezePlayersWhenAuthorityShardUnavailable = true;

    /** Re-promote frozen players back into a recovered authority shard after the recovery settle window. */
    public boolean repromotePlayersAfterAuthorityShardRecovery = true;

    /** Clear stale shadow/visibility/handoff-side state immediately when a shard becomes unavailable. */
    public boolean clearStaleStateWhenShardUnavailable = true;

    /**
     * Border tolerance for authority handoff. The old shard keeps authority inside this expanded
     * border band, which prevents west/east/west spam when the player stands on the seam.
     */
    public double handoffHysteresisBlocks = 4.0D;

    /** Minimum time between authority handoffs for a player. */
    public long handoffCooldownMillis = 750L;

    /**
     * Radius outside a shard boundary where the gateway mirrors non-authoritative
     * player snapshots into neighboring shards. This is the player equivalent of
     * Star Citizen-style shadow state: only one shard is authoritative, but nearby
     * shards can already know about the player before the handoff.
     */
    public double playerShadowRadiusBlocks = 20.0D;

    /** Minimum interval between shadow snapshot updates for the same player/shard pair. */
    public long playerShadowUpdateIntervalMillis = 100L;

    /** Enable mesh-controlled visibility between real gateway-connected players. */
    public boolean playerVisibilityEnabled = true;

    /** How often the gateway polls shards for nearby semantic player snapshots. */
    public long playerVisibilityIntervalMillis = 150L;

    /** Maximum distance where one player can see another through the mesh visibility layer. */
    public double playerVisibilityRadiusBlocks = 96.0D;

    /** Include non-authoritative shadow player records when building visibility sets. */
    public boolean playerVisibilityIncludeShadows = true;

    /** How long to keep a player visible if a shard temporarily omits its snapshot. */
    public long playerVisibilityMissingGraceMillis = 750L;

    /** Periodically mirror shard-owned player gameplay state back to the real gateway session. */
    public boolean playerStateSyncEnabled = true;

    /** How often the gateway polls the authority shard for player health/food/alive state. */
    public long playerStateSyncIntervalMillis = 250L;

    /** Radius used when asking the authority shard for the current player's state. */
    public double playerStateSyncQueryRadiusBlocks = 8.0D;

    /** Demo damage amount for player-to-player attack routing. */
    public double playerAttackDamage = 4.0D;

    /** Minimum time between accepted player attacks by the same attacker. */
    public long playerAttackCooldownMillis = 450L;

    /** Target-side invulnerability window after a successful mesh hit. */
    public long playerDamageInvulnerabilityMillis = 500L;

    /** Horizontal knockback strength calculated by the target player's authority shard. */
    public double playerKnockbackHorizontal = 0.65D;

    /** Upward knockback strength calculated by the target player's authority shard. */
    public double playerKnockbackVertical = 0.36D;

    /** Health restored by the authority shard during a mesh respawn. */
    public double playerRespawnHealth = 20.0D;

    /** Food restored by the authority shard during a mesh respawn. */
    public int playerRespawnFood = 20;

    /** If true, dead players cannot move or mutate/interact until respawn completes. */
    public boolean freezeDeadPlayersUntilRespawn = true;

    /** Enable vanilla-style fall damage routing through the player authority shard. */
    public boolean playerFallDamageEnabled = true;

    /** Fall distance in blocks that survival/adventure players can absorb before damage starts. */
    public double playerFallDamageSafeDistanceBlocks = 3.0D;

    /** Enable bed-backed death respawn. Last-location persistence is still only for reconnect/restart. */
    public boolean playerBedRespawnEnabled = true;

    /** Load the saved bed chunk before validating bed death respawn. */
    public boolean forceLoadBedChunkForRespawn = true;

    /** Enable real client-facing Minestom dimension type switching. Disable while debugging portal preview/chunk prewarm. */
    public boolean clientDimensionTypeSwitchingEnabled = false;

    /** Enable gateway-owned vanilla portal transfer foundation. */
    public boolean portalTransferEnabled = true;

    /** Enable Nether portal transfers between overworld and Nether mesh dimensions. */
    public boolean netherPortalTransferEnabled = true;

    /** Enable End portal transfers between overworld and End mesh dimensions. */
    public boolean endPortalTransferEnabled = true;

    /** Time survival/adventure players must remain in a Nether portal before transfer. ServerMesh defaults to instant mesh crossing. */
    public long netherPortalWarmupMillis = 0L;

    /** Time creative players must remain in a Nether portal before transfer. */
    public long netherPortalCreativeWarmupMillis = 0L;

    /** Time players must remain in an End portal before transfer. */
    public long endPortalWarmupMillis = 0L;

    /** Cooldown after any portal transfer to prevent bouncing between dimensions. */
    public long portalTransferCooldownMillis = 250L;

    /**
     * After a portal transfer, require the player to leave portal blocks before another
     * transfer may occur. This prevents overworld/nether bounce loops when the resolved
     * destination places the player inside the return portal, especially while client
     * dimension type switching is disabled for preview testing.
     */
    public boolean portalTransferRequireExitAfterTransfer = true;

    /** Radius of target-dimension chunks prewarmed around the destination. */
    public int portalTransferPreloadRadiusChunks = 2;

    /** Time to give the target Paper shard to complete /prewarm before gateway attach. Keep low for seamless portal crossing. */
    public long portalTransferPreloadWaitMillis = 0L;

    /** If true, fetch/load the whole transfer preload radius before moving the player. Disabled for fast seamless crossing. */
    public boolean portalTransferBlockingPreloadEnabled = false;

    /** If true, continue target chunk preloading asynchronously after the player transfer starts. */
    public boolean portalTransferBackgroundPreloadEnabled = true;

    /** Maximum time to wait for only the target center chunk before attaching the player. */
    public long portalTransferCenterChunkLoadTimeoutMillis = 120L;

    /** If true, clear every cached chunk for the target shard before transfer preload. Usually too expensive for portal crossing. */
    public boolean portalTransferInvalidateTargetShardBeforePreload = false;

    /** Require at least one configured shard route for the target dimension before transferring. */
    public boolean requirePortalTargetDimensionShard = true;

    /** Minimum Y retained when mapping a portal target position. */
    public double portalTargetMinY = -64.0D;

    /** Maximum Y retained when mapping a portal target position. */
    public double portalTargetMaxY = 320.0D;

    /** Enable the visual-only per-player portal preview pocket foundation. */
    public boolean portalPreviewEnabled = true;

    /** Log portal preview render/clear failures. */
    public boolean portalPreviewDebug = false;

    /** Search radius around a player for an active Nether portal face to preview. */
    public int portalPreviewSearchRadiusBlocks = 4;

    /**
     * Maximum distance used for look-ray portal discovery. This is separate
     * from the nearby fallback radius so the preview can start while the player
     * is looking at a portal from a few blocks away.
     */
    public int portalPreviewLookDistanceBlocks = 16;

    /** Maximum depth rendered while the player is entering/crossing the portal. */
    public int portalPreviewDepthBlocks = 24;

    /** Depth rendered while the player is outside and just looking through the portal. */
    public int portalPreviewOutsideDepthBlocks = 1;

    /**
     * If true, preview depth ramps from portalPreviewOutsideDepthBlocks to
     * portalPreviewDepthBlocks as the player enters the portal.
     */
    public boolean portalPreviewStagedDepthEnabled = true;

    /** Distance from the portal plane where the preview expands to full depth. */
    public double portalPreviewFullDepthDistanceBlocks = 2.25D;

    /** Distance from the portal plane where preview depth starts ramping up from the outside depth. */
    public double portalPreviewRampStartDistanceBlocks = 5.5D;

    /**
     * Maximum sideways context rendered at the deepest part of the target-side portal frustum.
     * The first layer behind the portal opening remains aperture-tight and then widens by depth.
     */
    public int portalPreviewLateralRadiusBlocks = 4;

    /**
     * Maximum vertical context rendered at the deepest part of the target-side portal frustum.
     * The first layer behind the portal opening remains aperture-tight and then widens by depth.
     */
    public int portalPreviewHeightBlocks = 2;

    /** Minimum refresh interval for the same player's same portal preview. */
    public long portalPreviewRefreshMillis = 50L;

    /** Send only preview coordinates whose final fake block state actually changed. */
    public boolean portalPreviewPacketDiffEnabled = true;

    /** Low-frequency keepalive for the client-only portal-surface mask. It must not run on every movement packet. */
    public long portalPreviewSurfaceMaskKeepAliveMillis = 500L;

    /** How long a non-mutating Paper portal resolve may be reused for the same source/target frame. */
    public long portalPreviewResolveCacheMillis = 500L;

    /** Enable reusing preview-time portal resolve data for the actual portal crossing. */
    public boolean portalPreviewTransferCacheEnabled = true;

    /** How long a preview-time target portal resolve may be used for a later physical crossing. */
    public long portalPreviewTransferCacheTtlMillis = 5000L;

    /** Minimum interval between refreshing the same player's preview-backed transfer hint. */
    public long portalPreviewTransferResolveRefreshMillis = 1000L;

    /** If true, preview-time portal prewarm also prepares target chunks for likely upcoming transfer. */
    public boolean portalPreviewTransferBackgroundPrewarmEnabled = true;

    /** Enable first-pass right-click/place/break routing against blocks visible through a portal preview. */
    public boolean portalThroughBlockInteractionEnabled = true;

    /** Maximum age for a preview block-to-target mapping used by through-portal interactions. */
    public long portalThroughBlockInteractionTtlMillis = 10000L;

    /** If true, successful through-portal mutations force a fresh preview frame. */
    public boolean portalThroughBlockInteractionRefreshAfterMutation = true;

    /** If true, print lightweight through-portal interaction routing diagnostics. */
    public boolean portalThroughBlockInteractionDebug = false;

    /** Enable first-pass visual-only mob/entity projection through an active portal preview. */
    public boolean portalThroughEntityProjectionEnabled = true;

    /** Legacy/general projection interval retained for compatibility with older configs. */
    public long portalThroughEntityProjectionIntervalMillis = 100L;

    /** Fast movement cadence for gateway-connected players projected through portals. */
    public long portalThroughPlayerProjectionLiveIntervalMillis = 50L;

    /** Slower cadence for Paper/node mob and optional fallback player snapshot polling. */
    public long portalThroughEntityProjectionNodePollIntervalMillis = 500L;

    /** Number of isolated workers used for slow node projection queries. */
    public int portalThroughEntityProjectionNodeQueryWorkers = 2;

    /** Query /players/near as a fallback for players unknown to this gateway. */
    public boolean portalThroughPlayerProjectionNodeFallbackEnabled = false;

    /** Ignore player projection position changes smaller than this amount. */
    public double portalThroughPlayerProjectionPositionEpsilonBlocks = 0.005D;

    /** Ignore player projection yaw/pitch changes smaller than this amount. */
    public double portalThroughPlayerProjectionRotationEpsilonDegrees = 0.35D;

    /** How often projection timing metrics are printed while projection debug is enabled. */
    public long portalThroughEntityProjectionPerformanceLogIntervalMillis = 5000L;

    /** Target-side radius around the previewed portal destination used for projected entity polling. */
    public double portalThroughEntityProjectionQueryRadiusBlocks = 24.0D;

    /** Maximum distance between a target entity and the preview mapping anchors before projection is rejected. */
    public double portalThroughEntityProjectionAnchorMaxDistanceBlocks = 16.0D;

    /** Maximum source-side distance from the viewer for a projected portal entity. */
    public double portalThroughEntityProjectionViewRadiusBlocks = 40.0D;

    /**
     * Only project target entities that are on the target-world side actually visible
     * through the selected portal face. This prevents a player standing on the same
     * relative side of the target portal from being duplicated beside/in front of the
     * source portal frame.
     */
    public boolean portalThroughEntityProjectionRequireTargetSide = true;

    /**
     * Minimum signed distance behind the target portal plane required for projection.
     * Keep this small so entities touching/crossing the aperture remain visible while
     * wrong-side entities are rejected.
     */
    public double portalThroughEntityProjectionTargetSideMarginBlocks = 0.05D;

    /** How long a projection may be absent before its client-side proxy entity is removed. */
    public long portalThroughEntityProjectionMissingGraceMillis = 2500L;

    /** Maximum number of preview block anchors used to compute target-to-source entity projection. */
    public int portalThroughEntityProjectionMaxAnchors = 512;

    /** Maximum age of the portal preview mapping used for entity projection. */
    public long portalThroughEntityProjectionContextTtlMillis = 15000L;

    /** If true, print rate-limited projection performance summaries and important projection errors. */
    public boolean portalThroughEntityProjectionDebug = false;

    /** Extremely noisy per-candidate projection logging. Keep disabled outside targeted debugging. */
    public boolean portalThroughEntityProjectionVerboseDebug = false;

    /** Include player snapshots from the target shard in through-portal visual projection. */
    public boolean portalThroughPlayerProjectionEnabled = true;

    /** Include shadow/prepared player snapshots when projecting players through portals. */
    public boolean portalThroughPlayerProjectionIncludeShadows = false;

    /** Keep dead target-side players visible through the portal projection, mainly for debugging. */
    public boolean portalThroughPlayerProjectionShowDeadPlayers = false;

    /** Grace window before removing portal-projected players that are no longer visible. */
    public long portalThroughPlayerProjectionMissingGraceMillis = 250L;

    /** Mirror lightweight live player visual state such as sneak/crouch, sprint, and arm swing onto portal fake players. */
    public boolean portalThroughPlayerProjectionVisualStateSyncEnabled = true;

    /** Also project currently connected gateway players directly when they are in the target dimension. */
    public boolean portalThroughPlayerProjectionUseGatewayLivePlayers = true;

    /** Preferred visible proxy entity type for through-portal player projection. */
    public String portalThroughPlayerProjectionEntityType = "minecraft:player";

    /** Fallback proxy entity type if the Minestom build cannot spawn minecraft:player as a generic entity. */
    public String portalThroughPlayerProjectionFallbackEntityType = "minecraft:armor_stand";

    /** How long target chunk snapshots may be reused while rendering portal preview frames. */
    public long portalPreviewSnapshotCacheMillis = 75L;

    /** Radius of target chunks to prewarm while the player is only previewing/approaching a portal. */
    public int portalPreviewPrewarmRadiusChunks = 2;

    /** Minimum interval between repeated preview prewarm attempts for the same player/target. */
    public long portalPreviewPrewarmRefreshMillis = 1000L;

    /**
     * Whether the preview renderer may hide the vanilla purple portal surface.
     *
     * Keep enabled for the portal-window illusion: when a preview is active, the
     * aperture should become the target view while obsidian/frame blocks remain real.
     */
    public boolean portalPreviewSuppressPortalSurface = true;

    /**
     * Client-side replacement used for the vanilla portal aperture while preview is active.
     *
     * Using an invisible non-portal block keeps the client from briefly re-rendering
     * nether_portal particles/overlay if the real chunk or a live update resends the
     * source portal surface between full preview refreshes. The default light block
     * is invisible to normal clients and also preserves a small amount of local
     * brightness when the portal aperture is hidden.
     */
    public String portalPreviewApertureReplacementBlock = "minecraft:light[level=15]";

    /**
     * If true, the purple portal aperture is only hidden once the player is close enough
     * for the preview range to reach full width. Keep this false for the portal-window
     * illusion: when a preview is active, the aperture should become the target view,
     * while obsidian/frame and surrounding blocks remain real.
     */
    public boolean portalPreviewSuppressSurfaceOnlyAtFullRange = false;

    /**
     * Require the player's look ray to intersect the connected vanilla portal
     * opening before drawing target-dimension preview blocks. This prevents the
     * preview pocket from being visible from the side of the obsidian frame.
     */
    public boolean portalPreviewRequireLookRayHitPortalOpening = true;

    /** Small tolerance for the portal-opening ray hit test. Keep tiny so side views do not leak preview blocks. */
    public double portalPreviewRayMarginBlocks = 0.05D;

    /**
     * Keep the preview anchored to the portal while the player is close to/in the
     * portal view zone, even if their crosshair temporarily points at the floor.
     */
    public boolean portalPreviewKeepAliveWhileNearPortal = true;

    /** Maximum distance from the portal plane where the keep-alive preview can stay active. */
    public double portalPreviewKeepAliveDistanceBlocks = 3.75D;

    /** Extra lateral tolerance around the connected portal opening for keep-alive. */
    public double portalPreviewKeepAliveLateralMarginBlocks = 1.25D;

    /** Extra vertical tolerance around the connected portal opening for keep-alive. */
    public double portalPreviewKeepAliveVerticalMarginBlocks = 1.75D;

    /**
     * Minimum horizontal yaw dot toward the side of the portal being previewed.
     * Uses yaw only so looking down at the floor does not incorrectly clear the preview.
     */
    public double portalPreviewKeepAliveMinHorizontalDot = 0.10D;

    /**
     * If true, every fake preview block is clipped against the portal opening from the player's eye.
     * Even when false, the preview renderer still aperture-clips distant/staged views so side context
     * cannot appear pasted around the portal frame from far away.
     */
    public boolean portalPreviewClipBlocksToEyeAperture = true;

    /**
     * If true, a preview block is only sent when a shrunken body of the block projects fully
     * through the portal aperture. This approximates an Immersive-Portals-style frame mask on
     * vanilla clients, which otherwise render fake blocks as normal cubes sticking out around
     * the obsidian frame.
     */
    public boolean portalPreviewRequireFullBlockApertureFit = true;

    /** Shrinks the tested preview block body before aperture projection, in block units. */
    public double portalPreviewApertureEdgeInsetBlocks = 0.18D;

    /**
     * Extra vertical aperture tolerance for target-side floor/ceiling preview blocks.
     *
     * A vanilla client has no real portal stencil, so we still keep lateral fitting strict
     * to avoid side leaks around the obsidian frame. Vertical fitting needs a softer
     * margin, otherwise floor blocks just behind the destination portal are rejected
     * because their lower cube corners project slightly below the bottom aperture edge.
     */
    public double portalPreviewApertureVerticalMarginBlocks = 1.15D;

    /**
     * Extra floor layers below the vanilla aperture that are allowed into the target-side
     * framed preview. These are still aperture-stenciled from the player's eye, so they
     * should extend visible target floor/depth without repainting the source-side floor.
     */
    public int portalPreviewFloorVisibleBelowApertureBlocks = 3;

    /** First target-side depth layer where the explicit floor strip is allowed. */
    public int portalPreviewFloorVisibleStartDepthBlocks = 1;

    /**
     * Extra side-wall layers outside the vanilla aperture that are allowed into the target-side
     * framed preview. These are side-face stenciled from the player's eye so source-world
     * bookshelves/walls visible inside the portal rectangle can become target-world blocks
     * without reintroducing player-side ghost slabs.
     */
    public int portalPreviewSideVisibleOutsideApertureBlocks = 2;

    /** First target-side depth layer where explicit side-wall strips are allowed. */
    public int portalPreviewSideVisibleStartDepthBlocks = 1;

    /**
     * Adds extra side-wall candidate columns using the actual eye-through-portal frustum.
     * This does not by itself paint target blocks: every candidate still has to pass the
     * aperture/face stencil. It only prevents close-range left/right target-side blocks
     * from being skipped because the rectangular candidate volume was too narrow.
     */
    public boolean portalPreviewFrustumSideCandidateExpansionEnabled = true;

    /** Maximum extra side-wall candidate columns produced by the frustum expansion. */
    public int portalPreviewFrustumSideCandidateMaxBlocks = 6;

    /** Small safety margin added to frustum side candidate expansion, in blocks. */
    public double portalPreviewFrustumSideCandidateMarginBlocks = 0.25D;

    /**
     * Extra aperture tolerance used only for side-wall face stenciling. Side faces
     * often appear as partial slices at the left/right portal edge, so they need a
     * looser face-overlap test than the center/full-cube stencil.
     */
    public double portalPreviewSideFaceApertureMarginBlocks = 0.20D;

    /**
     * Enables a portal-local side frustum stencil for left/right target-side blocks.
     * Unlike broad overdraw, this uses the eye-to-aperture frustum and only accepts
     * side blocks whose AABB overlaps the view volume through the portal opening.
     */
    public boolean portalPreviewSideFrustumStencilEnabled = true;

    /** Extra lateral guard for side-frustum overlap, in blocks. */
    public double portalPreviewSideFrustumLateralMarginBlocks = 0.20D;

    /** Extra vertical guard for side-frustum overlap, in blocks. */
    public double portalPreviewSideFrustumVerticalMarginBlocks = 0.35D;

    /**
     * Enables a narrow portal-local ownership band for the inner left/right aperture edges.
     * This is used after the strict side-face stencil: source side blocks in this band are
     * allowed to become the direct mapped target block, or the target-air mask if the target
     * coordinate is empty. It is not view-relative and it does not apply beside the frame on
     * the source side.
     */
    public boolean portalPreviewSideInteriorBandEnabled = true;

    /** Number of side-wall block columns outside the aperture that may be owned by the portal. */
    public int portalPreviewSideInteriorBandLateralBlocks = 2;

    /**
     * If true, hide source-world blocks on the same portal plane immediately beside
     * the aperture. These blocks are the common cause of source bookshelves/glowstone
     * appearing as thin vertical strips inside the portal view. This is mask-only: it
     * never paints target blocks beside the frame.
     */
    public boolean portalPreviewSamePlaneSideMaskEnabled = true;

    /** Number of same-plane side columns beside the aperture to mask. */
    public int portalPreviewSamePlaneSideMaskLateralBlocks = 1;

    /** Vertical guard around the aperture for same-plane side masking. */
    public double portalPreviewSamePlaneSideMaskVerticalMarginBlocks = 0.15D;

    /** Preserve obsidian/crying obsidian frame blocks when same-plane side masking. */
    public boolean portalPreviewSamePlaneSideMaskPreserveFrameBlocks = true;

    /** Extra lateral aperture margin for the side interior ownership band only. */
    public double portalPreviewSideInteriorBandApertureMarginBlocks = 0.85D;

    /** Extra vertical aperture margin for the side interior ownership band only. */
    public double portalPreviewSideInteriorBandVerticalMarginBlocks = 0.35D;


    /**
     * Mask source-side blocks in front of the portal plane when their visible side face
     * projects through the aperture. This is not a target render layer: it simply clips
     * the local/source side wall that vanilla would otherwise draw through the fake
     * portal opening at close side angles.
     */
    public boolean portalPreviewSourceFaceClipMaskEnabled = true;

    /** Number of source-side depth layers toward the player that may be clipped. */
    public int portalPreviewSourceFaceClipMaskDepthBlocks = 4;

    /** Number of left/right side columns outside the aperture that may be clipped. */
    public int portalPreviewSourceFaceClipMaskLateralBlocks = 2;

    /** Extra vertical guard around the aperture for source-side face clipping. */
    public double portalPreviewSourceFaceClipMaskVerticalMarginBlocks = 0.75D;

    /** Extra lateral guard around the aperture for source-side face projection. */
    public double portalPreviewSourceFaceClipMaskApertureMarginBlocks = 0.08D;

    /** Preserve obsidian/crying obsidian frame blocks while clipping source-side faces. */
    public boolean portalPreviewSourceFaceClipMaskPreserveFrameBlocks = true;

    /**
     * Limits the aggressive side/source cleanup masks to real near-portal views.
     * From a few blocks away at a shallow side angle the normal framed preview is
     * enough; running source-side clipping there makes bookshelves/glowstone beside
     * the physical frame disappear or look like they belong to the other world.
     */
    public boolean portalPreviewSideMaskCutoffEnabled = true;

    /** Maximum distance from the portal plane where side/source cleanup masks are active. */
    public double portalPreviewSideMaskMaxDistanceBlocks = 2.25D;

    /** Legacy value kept for existing configs; aperture visibility now uses portalPreviewSideMaskViewConeDot. */
    public double portalPreviewSideMaskMinLookDot = 0.32D;

    /** Extra aperture margin used when testing whether the side mask view ray still hits the opening. */
    public double portalPreviewSideMaskApertureMarginBlocks = 0.35D;

    /**
     * If true, side/source cleanup masks require the camera view cone to actually
     * see the portal aperture. This replaces the old portal-normal dot gate: valid
     * shallow aperture views stay active, while looking beside/around the frame
     * disables the aggressive side cleanup.
     */
    public boolean portalPreviewSideMaskRequireApertureVisible = true;

    /** Minimum dot between the camera look vector and a sampled aperture point. */
    public double portalPreviewSideMaskViewConeDot = 0.58D;

    /** Number of samples across the aperture used for the side-mask visibility gate. */
    public int portalPreviewSideMaskApertureSampleGrid = 3;

    /**
     * Enables a depth-preserving portal-local side ownership band. This is the
     * conservative fallback for near-camera side strips: when close to the portal,
     * the first few target-side left/right columns are owned by the portal view so
     * source bookshelves/smooth stone do not remain visible at the inner aperture edge.
     * It samples only the direct mapped target coordinate and never ray-marches or
     * pulls distant blocks forward.
     */
    public boolean portalPreviewSideOwnedBandEnabled = true;

    /** Number of left/right columns outside the aperture owned by the side band. */
    public int portalPreviewSideOwnedBandLateralBlocks = 2;

    /** Number of target-depth layers covered by the side ownership band. */
    public int portalPreviewSideOwnedBandDepthBlocks = 6;

    /** Extra vertical blocks around the aperture covered by the side ownership band. */
    public double portalPreviewSideOwnedBandVerticalMarginBlocks = 0.35D;

    /** Minimum staged range progress before the side ownership band is active. */
    public double portalPreviewSideOwnedBandMinRangeProgress = 0.55D;

    /**
     * Enables deterministic portal-local side-slice mapping for the first left/right
     * columns behind the portal plane. Unlike source-side masks, this renders or masks
     * direct target-side coordinates at their real depth so close-angle views see the
     * other world at the side edges without pulling distant blocks forward.
     */
    public boolean portalPreviewSideSliceMapperEnabled = true;

    /** Number of left/right columns outside the aperture sampled by the side-slice mapper. */
    public int portalPreviewSideSliceLateralBlocks = 3;

    /** Number of target-depth layers covered by the side-slice mapper. */
    public int portalPreviewSideSliceDepthBlocks = 8;

    /** Extra vertical aperture margin for side-slice visible-face projection. */
    public double portalPreviewSideSliceVerticalMarginBlocks = 0.75D;

    /** Extra lateral aperture margin for side-slice visible-face projection. */
    public double portalPreviewSideSliceApertureMarginBlocks = 0.30D;

    /**
     * If true, the gateway emits client-only ambient particles inside the portal preview
     * using the target-side biome sampled from the Paper chunk snapshots. These particles
     * are visual-only and stop as soon as the preview is no longer active.
     */
    public boolean portalPreviewParticlesEnabled = true;

    /** Minimum interval between preview particle bursts per player. */
    public long portalPreviewParticleIntervalMillis = 300L;

    /** Maximum individual client-only particle packets emitted per burst. */
    public int portalPreviewParticleSamplesPerBurst = 4;

    /** Maximum preview depth layer used when choosing target-side biome particles. */
    public int portalPreviewParticleDepthBlocks = 10;

    /** Small random spread around each aperture-clipped particle point. */
    public double portalPreviewParticleOffsetBlocks = 0.04D;

    /**
     * Number of samples per axis for side/floor/ceiling visible-face aperture tests.
     * A higher value catches thin visible strips at the inside portal edge without
     * using broad view-relative overdraw that can paint target blocks beside the frame.
     */
    public int portalPreviewEdgeFaceSampleGrid = 5;

    /**
     * If true, the portal preview owns a small predictive guard band around the exact
     * aperture projection. This prevents source-world edge blocks from remaining visible
     * when the exact cube/face test is a little too conservative. Target AIR still masks
     * the source block in this guard band.
     */
    public boolean portalPreviewPredictiveOverdrawEnabled = false;

    /** Extra lateral aperture margin for predictive portal-owned overdraw. */
    public double portalPreviewPredictiveOverdrawLateralMarginBlocks = 0.30D;

    /** Extra vertical aperture margin for predictive portal-owned overdraw. */
    public double portalPreviewPredictiveOverdrawVerticalMarginBlocks = 0.75D;

    /**
     * Maximum preview depth where predictive overdraw applies. 0 means all rendered
     * preview depths.
     */
    public int portalPreviewPredictiveOverdrawMaxDepthBlocks = 2;

    /**
     * If true, the portal view owns a small local same-plane edge band around the
     * aperture. This hides source-world blocks such as bookshelves/glowstone that
     * are visually inside the portal window but sit on/near the source portal plane.
     */
    public boolean portalPreviewLocalEdgeMaskEnabled = false;

    /** Number of lateral source-plane blocks outside the aperture that may be portal-owned. */
    public int portalPreviewLocalEdgeMaskLateralBlocks = 2;

    /** Number of vertical source-plane blocks outside the aperture that may be portal-owned. */
    public int portalPreviewLocalEdgeMaskVerticalBlocks = 1;

    /**
     * Number of source-side depth layers, starting at the portal plane, where the
     * local edge mask can hide source blocks. 1 means only the portal plane edge band.
     */
    public int portalPreviewLocalEdgeMaskDepthBlocks = 1;

    /** Extra aperture guard-band margin used by the local edge mask. */
    public double portalPreviewLocalEdgeMaskApertureMarginBlocks = 0.45D;

    /**
     * If true, never replace obsidian/crying-obsidian frame blocks with the local
     * edge mask even if their projection is inside the guard band.
     */
    public boolean portalPreviewLocalEdgeMaskPreserveFrameBlocks = true;

    /**
     * Hide source-world edge blocks that are actually visible through the portal aperture,
     * without allowing target-world blocks to paint outside the physical frame. This is a
     * mask-only pass: target blocks still need the stricter stencil checks.
     */
    public boolean portalPreviewInteriorEdgeMaskEnabled = true;

    /**
     * Maximum target-side depth where the interior aperture edge mask may hide source leaks.
     * 0 means all rendered preview depths.
     */
    public int portalPreviewInteriorEdgeMaskMaxDepthBlocks = 0;

    /**
     * Small lateral guard band for the interior aperture edge mask. Keep this tiny so it
     * hides source leaks at the inside edge without masking blocks beside the frame.
     */
    public double portalPreviewInteriorEdgeMaskLateralMarginBlocks = 0.22D;

    /**
     * Vertical guard band for the interior aperture edge mask. This is allowed to be larger
     * than the lateral margin so floor/ceiling edge leaks can be hidden cleanly.
     */
    public double portalPreviewInteriorEdgeMaskVerticalMarginBlocks = 1.50D;

    /**
     * If true, aperture-interior mask positions may render a solid target-side
     * block when one exists. Target painting still stays disabled for broad
     * predictive/local masks; this is only for the portal-owned aperture edge.
     */
    public boolean portalPreviewOwnedMaskTargetFillEnabled = true;

    /**
     * Legacy compatibility knob for older configs. Depth-collapsing target-air
     * raycast fill is intentionally disabled by default because copying deeper
     * target blocks into nearer portal-owned coordinates makes walls/floors appear
     * to move up to the portal. Deeper blocks should render at their real depth.
     */
    public int portalPreviewTargetAirRaycastDepthBlocks = 0;

    /**
     * Block sent when the portal owns a coordinate but the direct target sample is
     * air/missing. Keep this neutral by default; deeper target layers render real
     * target solids at their actual depth.
     */
    public String portalPreviewTargetAirMaskBlock = "minecraft:air";

    /**
     * Temporary diagnostic overlay for portal preview ownership. When enabled,
     * preview packets use colored debug blocks instead of real target blocks so
     * videos can show which layer owns a leaking edge. Disable for normal visual tests.
     */
    public boolean portalPreviewDebugOverlayEnabled = false;

    /** Block used for normal target-rendered preview coordinates in debug overlay mode. */
    public String portalPreviewDebugOverlayTargetBlock = "minecraft:lime_stained_glass";

    /** Block used for aperture mask coordinates in debug overlay mode. */
    public String portalPreviewDebugOverlayApertureBlock = "minecraft:yellow_stained_glass";

    /** Block used for mask-only coordinates that may direct-fill from target in debug overlay mode. */
    public String portalPreviewDebugOverlayOwnedMaskBlock = "minecraft:magenta_stained_glass";

    /** Block used for pure source-hide mask coordinates in debug overlay mode. */
    public String portalPreviewDebugOverlayMaskOnlyBlock = "minecraft:red_stained_glass";

    /**
     * Enable conservative client-side light compensation for preview blocks. This does not
     * change gateway chunk lighting; it only sends invisible fake light carrier blocks near
     * source light blocks that the portal preview temporarily hides.
     */
    public boolean portalPreviewLightCompensationEnabled = true;

    /** Fake vanilla block used as the light carrier for preview compensation. */
    public String portalPreviewLightCompensationBlock = "minecraft:light[level=15]";

    /** Maximum manhattan distance searched for an air position to hold a fake preview light carrier. */
    public int portalPreviewLightCompensationSearchRadiusBlocks = 2;

    /** If true, replacing a source light block with target air uses the light carrier directly. */
    public boolean portalPreviewLightCompensationReplaceAir = true;

    /** If true, add nearby invisible light carriers when a source light block becomes a non-light target block. */
    public boolean portalPreviewLightCompensationNearbyCarriers = true;

    /** If true, also try nearby carriers when the target preview itself is a light-emitting block. */
    public boolean portalPreviewLightCompensationForTargetLights = true;

    /** If true, distant portal previews use aperture clipping until the player is close to/inside the frame. */
    public boolean portalPreviewDistanceApertureClipEnabled = true;

    /**
     * Portal-plane distance where the target-side range volume is allowed to reach full lateral/vertical size.
     * Outside this distance, side/context range ramps down toward an aperture-only distant view.
     */
    public double portalPreviewFullRangeDistanceBlocks = 2.25D;

    /**
     * Experimental source-side ghost volume while the player is close to the portal.
     *
     * This is disabled by default. The stable vanilla-client portal illusion is a
     * portal-frame-clipped target view, like a window through the frame. Faking
     * blocks on the player side of the portal can create split floors or blocks
     * behind the camera because vanilla has no real stencil/mask.
     */
    public boolean portalPreviewEntryGhostEnabled = false;

    /** Maximum number of blocks toward the player that may be ghosted while entering a portal. */
    public int portalPreviewEntryGhostDepthBlocks = 6;

    /** Distance from the portal plane where source-side entry ghosting reaches full depth. */
    public double portalPreviewEntryGhostFullDistanceBlocks = 1.25D;

    /** Distance from the portal plane where source-side entry ghosting starts ramping in. */
    public double portalPreviewEntryGhostRampStartDistanceBlocks = 4.75D;

    /** Adds a vanilla-block fake fog layer near the end of the preview volume to reduce source-world bleed-through. */
    public boolean portalPreviewFadeAtMaxDepthEnabled = false;

    /** Number of deepest preview layers replaced with the fake fog/fade block at full preview depth. */
    public int portalPreviewFadeDepthBlocks = 4;

    /**
     * Block used as the no-client-mod fake fog/fade at the end of the preview volume.
     * Tinted glass is translucent, so it reads more like fog than a solid wall.
     */
    public String portalPreviewFadeBlock = "minecraft:tinted_glass";

    /** How often the gateway polls online shards for semantic entity snapshots. */
    public long entityStreamIntervalMillis = 250L;

    /** Entity interest radius around each player. */
    public double entityStreamRadiusBlocks = 96.0D;

    /** Extra time before despawning an entity that disappeared from shard interest results. */
    public long entityMissingDespawnMillis = 1250L;

    /** Enable gateway-coordinated semantic entity authority transfer between shards. */
    public boolean entityHandoffEnabled = true;

    /** How far an entity must enter the new shard before handoff begins. */
    public double entityHandoffHysteresisBlocks = 2.0D;

    /** Minimum time between transfers for the same entity. */
    public long entityHandoffCooldownMillis = 1500L;

    public List<ShardRoute> shards = new ArrayList<>(List.of(
            new ShardRoute("west", "http://127.0.0.1:25610", new RegionBounds(-30000000, -1, -30000000, 30000000), MeshDimension.OVERWORLD),
            new ShardRoute("east", "http://127.0.0.1:25611", new RegionBounds(0, 30000000, -30000000, 30000000), MeshDimension.OVERWORLD)
    ));
}