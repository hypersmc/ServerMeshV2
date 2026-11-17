package com.servermesh.gateway.test;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.player.GatewayPlayerSnapshots;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.player.PlayerPersistenceStore;
import com.servermesh.gateway.player.PlayerSafeJoinManager;
import com.servermesh.gateway.routing.RegionDirectory;

import net.kyori.adventure.text.Component;
import net.minestom.server.MinecraftServer;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Guided, repeatable one-world validation suite.
 *
 * The suite mixes automatic observations with explicit tester confirmations. Game-mode steps are
 * actively applied to both the gateway player and the authoritative Paper snapshot. Reconnect and
 * safe-join steps compare against the accepted disconnect position, not the position at which the
 * instruction was first displayed.
 */
public final class CoreGameplayTestManager implements AutoCloseable {
    private static final String SUITE_VERSION = "2";

    public enum Result {
        PENDING,
        PASSED,
        PARTIAL,
        FAILED,
        SKIPPED
    }

    private enum AutoCheck {
        MANUAL,
        WALK_DISTANCE,
        SHARD_HANDOFF,
        DEATH,
        RESPAWN,
        RECONNECT,
        SAFE_JOIN_RECOVERY
    }

    private record TestStep(String id,
                            String title,
                            String instruction,
                            AutoCheck autoCheck,
                            String forcedGameMode) {
    }

    private final AuthorityRouter authorityRouter;
    private final PlayerDimensionManager playerDimensions;
    private final PlayerSafeJoinManager safeJoinManager;
    private final RegionDirectory directory;
    private final PlayerPersistenceStore persistenceStore;
    private final CoreGameplayReportStore reportStore;
    private final List<TestStep> steps = createCoreSteps();
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    private final ScheduledExecutorService uiScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "servermesh-core-test-ui");
        thread.setDaemon(true);
        return thread;
    });

    public CoreGameplayTestManager(AuthorityRouter authorityRouter,
                                   PlayerDimensionManager playerDimensions,
                                   PlayerSafeJoinManager safeJoinManager,
                                   RegionDirectory directory,
                                   PlayerPersistenceStore persistenceStore,
                                   GatewayConfig config) {
        this.authorityRouter = authorityRouter;
        this.playerDimensions = playerDimensions;
        this.safeJoinManager = safeJoinManager;
        this.directory = directory;
        this.persistenceStore = persistenceStore;
        this.reportStore = new CoreGameplayReportStore(config.coreTestReportDirectory, config.coreTestReportKeepPerPlayer);
        uiScheduler.scheduleWithFixedDelay(this::refreshUi, 1L, 1L, TimeUnit.SECONDS);
    }

    public void start(Player player) {
        if (player == null) {
            return;
        }
        if (safeJoinManager.isWaiting(player)) {
            player.sendMessage(Component.text("Cannot start the core test while safe join is waiting: "
                    + safeJoinManager.status(player)));
            return;
        }
        Session previous = sessions.remove(player.getUuid());
        if (previous != null) {
            if (!previous.finished) {
                previous.finished = true;
                previous.cancelled = true;
                previous.completedAtMillis = System.currentTimeMillis();
                previous.notes.put(previous.index, "replaced by a new core test");
                StepRuntime runtime = previous.stepRuntime.computeIfAbsent(previous.index, ignored -> new StepRuntime());
                runtime.completedAtMillis = previous.completedAtMillis;
                runtime.endState = captureStepState(player);
                saveCheckpoint(previous, player, "replaced-by-new-test");
            }
            restoreMode(player, previous);
        }
        Session session = new Session(
                player.getUuid(),
                player.getUsername(),
                GatewayPlayerSnapshots.gameModeKey(player),
                GatewayPlayerSnapshots.shouldAllowFlying(GatewayPlayerSnapshots.gameModeKey(player), player),
                player.isFlying(),
                player.getPosition(),
                authorityRouter.authorityShardId(player.getUuid()),
                System.currentTimeMillis()
        );
        for (int i = 0; i < steps.size(); i++) {
            session.results.put(i, Result.PENDING);
        }
        sessions.put(player.getUuid(), session);
        player.sendMessage(Component.text("ServerMesh one-world core validation started: " + steps.size() + " steps."));
        player.sendMessage(Component.text("Use /servermesh test pass, partial, fail, skip, status, report, or cancel."));
        enterCurrentStep(player, session);
        saveCheckpoint(session, player, "started");
    }

    public void status(Player player) {
        Session session = session(player);
        if (session == null) {
            player.sendMessage(Component.text("No ServerMesh core test. Start with /servermesh test start core"));
            return;
        }
        if (session.finished) {
            player.sendMessage(Component.text("The latest ServerMesh core test is complete or cancelled."));
            printSummary(player, session, false);
            return;
        }
        showStep(player, session, true);
    }

    public void pass(Player player, String note) {
        if (noteSuggestsPartial(note)) {
            player.sendMessage(Component.text("The note describes a remaining problem, so this result was recorded as PARTIAL."));
            completeManual(player, Result.PARTIAL, note);
            return;
        }
        completeManual(player, Result.PASSED, note);
    }

    public void partial(Player player, String note) {
        completeManual(player, Result.PARTIAL, note);
    }

    public void fail(Player player, String note) {
        completeManual(player, Result.FAILED, note);
    }

    public void skip(Player player, String note) {
        completeManual(player, Result.SKIPPED, note);
    }

    public void cancel(Player player) {
        Session session = session(player);
        if (session == null || session.finished) {
            player.sendMessage(Component.text("No active ServerMesh core test."));
            return;
        }
        session.finished = true;
        session.cancelled = true;
        session.completedAtMillis = System.currentTimeMillis();
        session.notes.put(session.index, "test cancelled here");
        StepRuntime runtime = session.stepRuntime.computeIfAbsent(session.index, ignored -> new StepRuntime());
        runtime.completedAtMillis = session.completedAtMillis;
        runtime.endState = captureStepState(player);
        restoreMode(player, session);
        player.sendActionBar(Component.empty());
        saveCheckpoint(session, player, "cancelled");
        player.sendMessage(Component.text("ServerMesh core validation cancelled at step "
                + (session.index + 1) + "/" + steps.size() + "."));
        printSummary(player, session, false);
    }

    public void report(Player player) {
        Session session = session(player);
        if (session == null) {
            reportStore.latest().ifPresentOrElse(saved -> {
                player.sendMessage(Component.text("Latest ServerMesh core test report:"));
                player.sendMessage(Component.text(saved.textDisplay()));
                player.sendMessage(Component.text(saved.jsonDisplay()));
            }, () -> player.sendMessage(Component.text("No ServerMesh core test report.")));
            return;
        }
        printSummary(player, session, false);
    }

    public void reportChat(Player player, int requestedPage) {
        Session session = session(player);
        if (session == null) {
            player.sendMessage(Component.text("No in-memory ServerMesh core test report. Use /servermesh test reports for saved files."));
            return;
        }
        int pageSize = 5;
        int pages = Math.max(1, (steps.size() + pageSize - 1) / pageSize);
        int page = Math.max(1, Math.min(requestedPage, pages));
        int start = (page - 1) * pageSize;
        int end = Math.min(steps.size(), start + pageSize);
        player.sendMessage(Component.text("Core report page " + page + "/" + pages));
        for (int i = start; i < end; i++) {
            Result result = session.results.getOrDefault(i, Result.PENDING);
            String note = session.notes.getOrDefault(i, "");
            player.sendMessage(Component.text(String.format(Locale.ROOT, "%02d %-7s %s%s", i + 1,
                    result.name(), steps.get(i).title, note.isBlank() ? "" : " - " + note)));
        }
    }

    public void saveReport(Player player) {
        Session session = session(player);
        if (session == null) {
            player.sendMessage(Component.text("No ServerMesh core test to save."));
            return;
        }
        saveCheckpoint(session, player, "manual-save");
        sendSavedPaths(player, session);
    }

    public void listReports(Player player) {
        List<java.nio.file.Path> reports = reportStore.recentTextReports(8);
        if (reports.isEmpty()) {
            player.sendMessage(Component.text("No saved ServerMesh core test reports in " + reportStore.directory()));
            return;
        }
        player.sendMessage(Component.text("Recent ServerMesh core test reports:"));
        for (java.nio.file.Path report : reports) {
            player.sendMessage(Component.text(report.toString()));
        }
    }

    public void onMove(Player player, Pos acceptedPosition) {
        Session session = session(player);
        if (session == null || session.finished || acceptedPosition == null) {
            return;
        }
        TestStep step = steps.get(session.index);
        if (step.autoCheck == AutoCheck.WALK_DISTANCE) {
            if (horizontalDistance(session.stepStartPosition, acceptedPosition) >= 5.0D) {
                completeAutomatic(player, session, "walked at least 5 blocks");
            }
            return;
        }
        if (step.autoCheck == AutoCheck.SHARD_HANDOFF) {
            observeShardHandoff(player, session);
        }
    }

    public void onDeath(Player player) {
        Session session = session(player);
        if (session == null || session.finished) {
            return;
        }
        if (steps.get(session.index).autoCheck == AutoCheck.DEATH) {
            completeAutomatic(player, session, "gateway observed PlayerDeathEvent");
        }
    }

    public void onRespawn(Player player) {
        Session session = session(player);
        if (session == null || session.finished) {
            return;
        }
        if (steps.get(session.index).autoCheck == AutoCheck.RESPAWN) {
            completeAutomatic(player, session, "gateway observed PlayerRespawnEvent");
        }
    }

    public void onDisconnect(Player player) {
        Session session = session(player);
        if (session == null || session.finished) {
            return;
        }
        AutoCheck check = steps.get(session.index).autoCheck;
        if (check != AutoCheck.RECONNECT && check != AutoCheck.SAFE_JOIN_RECOVERY) {
            saveCheckpoint(session, player, "disconnect");
            return;
        }
        session.reconnectDisconnectSeen = true;
        session.reconnectExpectedPosition = player.getPosition();
        session.reconnectExpectedDimension = playerDimensions.dimension(player);
        session.reconnectExpectedShard = authorityRouter.authorityShardId(player.getUuid());
        session.reconnectPersistedDescription = persistenceStore.describe(player.getUuid());
        session.lastNote = "disconnect observed at " + session.reconnectExpectedDimension + " "
                + formatPos(session.reconnectExpectedPosition) + "; persisted=" + session.reconnectPersistedDescription;
        System.out.printf("[gateway] core reconnect checkpoint player=%s check=%s expected=%s %s authority=%s persisted=%s%n",
                player.getUsername(), check, session.reconnectExpectedDimension,
                formatPos(session.reconnectExpectedPosition), session.reconnectExpectedShard,
                session.reconnectPersistedDescription);
        StepRuntime runtime = session.stepRuntime.computeIfAbsent(session.index, ignored -> new StepRuntime());
        runtime.details.put("disconnectExpectedDimension", nullToEmpty(session.reconnectExpectedDimension));
        runtime.details.put("disconnectExpectedPosition", formatPos(session.reconnectExpectedPosition));
        runtime.details.put("disconnectExpectedShard", nullToEmpty(session.reconnectExpectedShard));
        runtime.details.put("disconnectPersistedState", session.reconnectPersistedDescription);
        saveCheckpoint(session, player, "disconnect");
    }

    public void onSafeJoinHold(Player player) {
        Session session = session(player);
        if (session == null || session.finished || steps.get(session.index).autoCheck != AutoCheck.SAFE_JOIN_RECOVERY) {
            return;
        }
        session.safeJoinHoldObserved = true;
        session.safeJoinHoldStatus = safeJoinManager.status(player);
        session.lastNote = "safe hold observed: " + session.safeJoinHoldStatus;
        System.out.printf("[gateway] core safe-join hold observed player=%s status=%s%n",
                player.getUsername(), session.safeJoinHoldStatus);
        StepRuntime runtime = session.stepRuntime.computeIfAbsent(session.index, ignored -> new StepRuntime());
        runtime.details.put("safeJoinHoldObserved", "true");
        runtime.details.put("safeJoinHoldStatus", session.safeJoinHoldStatus);
        saveCheckpoint(session, player, "safe-join-hold");
    }

    public void onJoin(Player player) {
        Session session = session(player);
        if (session == null || session.finished || !session.reconnectDisconnectSeen) {
            return;
        }
        AutoCheck check = steps.get(session.index).autoCheck;
        if (check == AutoCheck.RECONNECT) {
            validateReconnect(player, session, false);
        } else if (check == AutoCheck.SAFE_JOIN_RECOVERY) {
            validateReconnect(player, session, true);
        }
    }

    public boolean hasActiveSession(Player player) {
        Session session = session(player);
        return session != null && !session.finished;
    }

    private void observeShardHandoff(Player player, Session session) {
        String currentDimension = playerDimensions.dimension(player);
        if (!session.stepStartDimension.equals(currentDimension)) {
            completeStep(player, session, Result.FAILED,
                    "dimension changed during one-world handoff test " + session.stepStartDimension + " -> " + currentDimension);
            return;
        }
        String currentShard = authorityRouter.authorityShardId(player.getUuid());
        if (currentShard == null || currentShard.isBlank()) {
            return;
        }
        Optional<ShardRoute> strictRoute = directory.byId(currentDimension, currentShard);
        if (strictRoute.isEmpty()) {
            String routeDimension = authorityRouter.authorityDimension(player.getUuid());
            completeStep(player, session, Result.FAILED,
                    "authority shard " + currentShard + " belongs to " + routeDimension
                            + " while player dimension is " + currentDimension);
            return;
        }
        if (session.stepStartShard != null && !currentShard.equals(session.stepStartShard)) {
            completeAutomatic(player, session,
                    "authority changed " + session.stepStartShard + " -> " + currentShard
                            + " within " + currentDimension);
        }
    }

    private void validateReconnect(Player player, Session session, boolean requireSafeHold) {
        Pos expected = session.reconnectExpectedPosition;
        Pos actual = player.getPosition();
        String expectedDimension = session.reconnectExpectedDimension;
        String actualDimension = playerDimensions.dimension(player);
        double distance = distance(expected, actual);
        boolean dimensionMatches = expectedDimension != null && expectedDimension.equals(actualDimension);
        String actualShard = authorityRouter.authorityShardId(player.getUuid());
        boolean authorityMatchesDimension = actualShard != null && directory.byId(actualDimension, actualShard).isPresent();

        if (requireSafeHold && !session.safeJoinHoldObserved) {
            completeStep(player, session, Result.FAILED,
                    "reconnected without observing safe hold; actual=" + actualDimension + " " + formatPos(actual)
                            + " persisted=" + persistenceStore.describe(player.getUuid()));
            return;
        }
        if (dimensionMatches && distance <= 1.5D && authorityMatchesDimension) {
            String note = (requireSafeHold ? "safe hold and release restored" : "reconnected at saved disconnect position")
                    + " " + formatPos(actual) + " delta=" + String.format(Locale.ROOT, "%.2f", distance)
                    + " authority=" + actualShard
                    + (requireSafeHold ? " hold=" + session.safeJoinHoldStatus : "")
                    + " persisted=" + persistenceStore.describe(player.getUuid());
            completeAutomatic(player, session, note);
        } else {
            completeStep(player, session, Result.FAILED,
                    "reconnect mismatch expected=" + expectedDimension + " " + formatPos(expected)
                            + " authority=" + session.reconnectExpectedShard
                            + " actual=" + actualDimension + " " + formatPos(actual)
                            + " authority=" + actualShard
                            + " delta=" + String.format(Locale.ROOT, "%.2f", distance)
                            + " dimensionAuthorityValid=" + authorityMatchesDimension
                            + " persisted=" + persistenceStore.describe(player.getUuid()));
        }
    }

    private void completeManual(Player player, Result result, String note) {
        Session session = session(player);
        if (session == null || session.finished) {
            player.sendMessage(Component.text("No active ServerMesh core test."));
            return;
        }
        TestStep step = steps.get(session.index);
        if (step.autoCheck != AutoCheck.MANUAL && result == Result.PASSED) {
            player.sendMessage(Component.text("This step is automatically observed. Use partial, fail or skip if it cannot complete."));
            return;
        }
        if (result == Result.PASSED && !forcedModeReady(player, step)) {
            String actual = GatewayPlayerSnapshots.gameModeKey(player);
            player.sendMessage(Component.text("Cannot pass this step: expected game mode " + step.forcedGameMode
                    + " but gateway currently reports " + actual + ". Reapplying it now."));
            applyStepGameMode(player, session, step);
            return;
        }
        completeStep(player, session, result, note == null || note.isBlank() ? "manual tester result" : note);
    }

    private void completeAutomatic(Player player, Session session, String note) {
        completeStep(player, session, Result.PASSED, note);
    }

    private synchronized void completeStep(Player player, Session session, Result result, String note) {
        if (session.finished || sessions.get(player.getUuid()) != session) {
            return;
        }
        int completedIndex = session.index;
        session.results.put(completedIndex, result);
        session.notes.put(completedIndex, note == null ? "" : note);
        StepRuntime runtime = session.stepRuntime.computeIfAbsent(completedIndex, ignored -> new StepRuntime());
        runtime.completedAtMillis = System.currentTimeMillis();
        runtime.endState = captureStepState(player);
        copyCurrentDiagnostics(session, runtime);
        TestStep completed = steps.get(completedIndex);
        player.sendMessage(Component.text("[" + result.name() + "] " + completed.title
                + (note == null || note.isBlank() ? "" : " - " + note)));
        session.index++;
        if (session.index >= steps.size()) {
            finish(player, session);
            return;
        }
        enterCurrentStep(player, session);
        saveCheckpoint(session, player, "step-" + completed.id + "-" + result.name().toLowerCase(Locale.ROOT));
    }

    private void enterCurrentStep(Player player, Session session) {
        if (session.finished || session.index < 0 || session.index >= steps.size()) {
            return;
        }
        TestStep step = steps.get(session.index);
        session.stepStartedAtMillis = System.currentTimeMillis();
        StepRuntime runtime = new StepRuntime();
        runtime.startedAtMillis = session.stepStartedAtMillis;
        runtime.startState = captureStepState(player);
        session.stepRuntime.put(session.index, runtime);
        session.stepStartPosition = player.getPosition();
        session.stepStartShard = authorityRouter.authorityShardId(player.getUuid());
        session.stepStartDimension = playerDimensions.dimension(player);
        session.reconnectDisconnectSeen = false;
        session.reconnectExpectedPosition = null;
        session.reconnectExpectedDimension = null;
        session.reconnectExpectedShard = null;
        session.reconnectPersistedDescription = "";
        session.safeJoinHoldObserved = false;
        session.safeJoinHoldStatus = "";
        session.lastNote = "";
        applyStepGameMode(player, session, step);
        showStep(player, session, true);
    }

    private void applyStepGameMode(Player player, Session session, TestStep step) {
        if (step.forcedGameMode == null || step.forcedGameMode.isBlank() || !player.isOnline()) {
            return;
        }
        applyAndSyncGameMode(player, step.forcedGameMode, "core-test-" + step.id);
        if (player.getInstance() != null) {
            player.getInstance().scheduleNextTick(instance -> {
                if (player.isOnline() && sessions.get(player.getUuid()) == session && !session.finished
                        && steps.get(session.index).id.equals(step.id)) {
                    applyAndSyncGameMode(player, step.forcedGameMode, "core-test-confirm-" + step.id);
                    String actual = GatewayPlayerSnapshots.gameModeKey(player);
                    if (!step.forcedGameMode.equals(actual)) {
                        player.sendMessage(Component.text("ServerMesh test could not hold requested game mode "
                                + step.forcedGameMode + "; actual=" + actual + "."));
                    }
                }
            });
        }
    }

    private void applyAndSyncGameMode(Player player, String gameMode, String reason) {
        boolean allowFlying = "creative".equals(gameMode) || "spectator".equals(gameMode);
        boolean flying = "spectator".equals(gameMode);
        GatewayPlayerSnapshots.applyGameMode(player, gameMode, allowFlying, flying);
        if (!authorityRouter.syncPlayerState(player, reason)) {
            player.sendMessage(Component.text("ServerMesh applied " + gameMode
                    + " locally, but could not immediately sync it to Paper authority."));
        }
    }

    private boolean forcedModeReady(Player player, TestStep step) {
        return step.forcedGameMode == null || step.forcedGameMode.isBlank()
                || step.forcedGameMode.equals(GatewayPlayerSnapshots.gameModeKey(player));
    }

    private void showStep(Player player, Session session, boolean chat) {
        TestStep step = steps.get(session.index);
        String prefix = "Core test " + (session.index + 1) + "/" + steps.size();
        if (chat) {
            player.sendMessage(Component.text(""));
            player.sendMessage(Component.text("=== " + prefix + ": " + step.title + " ==="));
            player.sendMessage(Component.text(step.instruction));
            if (step.forcedGameMode != null) {
                player.sendMessage(Component.text("Required mode: " + step.forcedGameMode
                        + " | actual: " + GatewayPlayerSnapshots.gameModeKey(player)));
            }
            player.sendMessage(Component.text("Dimension: " + playerDimensions.dimension(player)
                    + " | authority: " + authorityRouter.authorityShardId(player.getUuid())
                    + " | authority dimension: " + authorityRouter.authorityDimension(player.getUuid())));
            player.sendMessage(Component.text(step.autoCheck == AutoCheck.MANUAL
                    ? "Confirm with /servermesh test pass, partial, fail, or skip."
                    : "This step passes automatically when observed. Use partial/fail/skip if blocked."));
        }
        String modeSuffix = step.forcedGameMode == null ? "" : " | mode=" + GatewayPlayerSnapshots.gameModeKey(player);
        player.sendActionBar(Component.text(prefix + " | " + step.title + modeSuffix));
    }

    private void finish(Player player, Session session) {
        session.finished = true;
        session.completedAtMillis = System.currentTimeMillis();
        restoreMode(player, session);
        player.sendActionBar(Component.text("ServerMesh core validation complete"));
        saveCheckpoint(session, player, "completed");
        player.sendMessage(Component.text("ServerMesh one-world core validation complete."));
        printSummary(player, session, true);
    }

    private void restoreMode(Player player, Session session) {
        GatewayPlayerSnapshots.applyGameMode(player, session.originalGameMode,
                session.originalAllowFlying, session.originalFlying);
        authorityRouter.syncPlayerState(player, "core-test-restore-original-mode");
    }

    private void printSummary(Player player, Session session, boolean finalReport) {
        CoreGameplayReport.Counts counts = countResults(session);
        player.sendMessage(Component.text("Core report: passed=" + counts.passed() + " partial=" + counts.partial()
                + " failed=" + counts.failed() + " skipped=" + counts.skipped() + " pending=" + counts.pending()));
        sendSavedPaths(player, session);
        player.sendMessage(Component.text("Use /servermesh test report chat [page] for five results at a time."));
        System.out.printf("[gateway] core test report player=%s passed=%d partial=%d failed=%d skipped=%d pending=%d duration=%dms%n",
                session.username, counts.passed(), counts.partial(), counts.failed(), counts.skipped(), counts.pending(),
                System.currentTimeMillis() - session.startedAtMillis);
    }

    private void sendSavedPaths(Player player, Session session) {
        CoreGameplayReportStore.SavedReport saved = session.lastSavedReport;
        if (saved == null) {
            player.sendMessage(Component.text("Report has not been written yet."));
            return;
        }
        player.sendMessage(Component.text("Saved text: " + saved.textDisplay()));
        player.sendMessage(Component.text("Saved JSON: " + saved.jsonDisplay()));
    }

    private CoreGameplayReport.Counts countResults(Session session) {
        int passed = 0;
        int partial = 0;
        int failed = 0;
        int skipped = 0;
        int pending = 0;
        for (int i = 0; i < steps.size(); i++) {
            switch (session.results.getOrDefault(i, Result.PENDING)) {
                case PASSED -> passed++;
                case PARTIAL -> partial++;
                case FAILED -> failed++;
                case SKIPPED -> skipped++;
                case PENDING -> pending++;
            }
        }
        return new CoreGameplayReport.Counts(passed, partial, failed, skipped, pending);
    }

    private void saveCheckpoint(Session session, Player player, String reason) {
        if (session == null) {
            return;
        }
        try {
            session.lastSavedReport = reportStore.save(buildReport(session, player, reason));
        } catch (Exception e) {
            System.err.printf("[gateway] failed saving core test report for %s: %s%n", session.username, e.getMessage());
            if (player != null && player.isOnline()) {
                player.sendMessage(Component.text("ServerMesh could not save the core test report: " + e.getMessage()));
            }
        }
    }

    private CoreGameplayReport buildReport(Session session, Player player, String reason) {
        long now = System.currentTimeMillis();
        CoreGameplayReport.RuntimeState runtimeState = captureRuntimeState(player);
        List<CoreGameplayReport.Step> reportSteps = new ArrayList<>(steps.size());
        for (int i = 0; i < steps.size(); i++) {
            TestStep step = steps.get(i);
            StepRuntime stepRuntime = session.stepRuntime.get(i);
            CoreGameplayReport.StepState endState = stepRuntime == null ? null : stepRuntime.endState;
            if (i == session.index && !session.finished && player != null) {
                endState = captureStepState(player);
            }
            reportSteps.add(new CoreGameplayReport.Step(
                    i + 1, step.id, step.title, step.instruction, step.autoCheck.name(), step.forcedGameMode,
                    session.results.getOrDefault(i, Result.PENDING).name(), session.notes.getOrDefault(i, ""),
                    stepRuntime == null || stepRuntime.startedAtMillis <= 0L ? null : stepRuntime.startedAtMillis,
                    stepRuntime == null || stepRuntime.completedAtMillis <= 0L ? null : stepRuntime.completedAtMillis,
                    stepRuntime == null ? null : stepRuntime.startState, endState,
                    stepRuntime == null ? Map.of() : Map.copyOf(stepRuntime.details)
            ));
        }
        int currentStep = session.finished ? Math.min(steps.size(), session.index) : Math.min(steps.size(), session.index + 1);
        return new CoreGameplayReport(
                1, "one-world-core", SUITE_VERSION, session.playerId.toString(), session.username,
                session.startedAtMillis, now, session.completedAtMillis > 0L ? session.completedAtMillis : null,
                session.finished, session.cancelled, reason, currentStep, steps.size(), countResults(session),
                runtimeState, List.copyOf(reportSteps)
        );
    }

    private CoreGameplayReport.RuntimeState captureRuntimeState(Player player) {
        if (player == null) {
            return null;
        }
        return new CoreGameplayReport.RuntimeState(
                playerDimensions.dimension(player),
                authorityRouter.authorityShardId(player.getUuid()),
                authorityRouter.authorityDimension(player.getUuid()),
                toReportPosition(player.getPosition()),
                persistenceStore.describe(player.getUuid()),
                safeJoinManager.status(player)
        );
    }

    private CoreGameplayReport.StepState captureStepState(Player player) {
        if (player == null) {
            return null;
        }
        return new CoreGameplayReport.StepState(
                playerDimensions.dimension(player),
                authorityRouter.authorityShardId(player.getUuid()),
                authorityRouter.authorityDimension(player.getUuid()),
                toReportPosition(player.getPosition()),
                GatewayPlayerSnapshots.gameModeKey(player),
                persistenceStore.describe(player.getUuid()),
                safeJoinManager.status(player)
        );
    }

    private void copyCurrentDiagnostics(Session session, StepRuntime runtime) {
        if (session.reconnectExpectedPosition != null) {
            runtime.details.put("reconnectExpectedPosition", formatPos(session.reconnectExpectedPosition));
        }
        if (session.reconnectExpectedDimension != null) {
            runtime.details.put("reconnectExpectedDimension", session.reconnectExpectedDimension);
        }
        if (session.reconnectExpectedShard != null) {
            runtime.details.put("reconnectExpectedShard", session.reconnectExpectedShard);
        }
        if (session.reconnectPersistedDescription != null && !session.reconnectPersistedDescription.isBlank()) {
            runtime.details.put("reconnectPersistedState", session.reconnectPersistedDescription);
        }
        if (session.safeJoinHoldObserved) {
            runtime.details.put("safeJoinHoldObserved", "true");
            runtime.details.put("safeJoinHoldStatus", session.safeJoinHoldStatus);
        }
        if (session.lastNote != null && !session.lastNote.isBlank()) {
            runtime.details.put("lastObservation", session.lastNote);
        }
    }

    private static CoreGameplayReport.Position toReportPosition(Pos pos) {
        if (pos == null) {
            return null;
        }
        return new CoreGameplayReport.Position(pos.x(), pos.y(), pos.z(), pos.yaw(), pos.pitch());
    }

    private void refreshUi() {
        try {
            for (Session session : sessions.values()) {
                if (session.finished) {
                    continue;
                }
                Player player = findOnlinePlayer(session.playerId);
                if (player == null || safeJoinManager.isWaiting(player)) {
                    continue;
                }
                if (player.getInstance() != null) {
                    player.getInstance().scheduleNextTick(instance -> {
                        if (player.isOnline() && sessions.get(player.getUuid()) == session && !session.finished) {
                            TestStep current = steps.get(session.index);
                            if (!forcedModeReady(player, current)) {
                                applyStepGameMode(player, session, current);
                            }
                            showStep(player, session, false);
                        }
                    });
                }
            }
        } catch (Throwable t) {
            System.err.println("[gateway] core test UI refresh failed: " + t.getMessage());
        }
    }

    private Player findOnlinePlayer(UUID playerId) {
        for (Player player : MinecraftServer.getConnectionManager().getOnlinePlayers()) {
            if (player.getUuid().equals(playerId)) {
                return player;
            }
        }
        return null;
    }

    private Session session(Player player) {
        return player == null ? null : sessions.get(player.getUuid());
    }

    private static boolean noteSuggestsPartial(String note) {
        if (note == null || note.isBlank()) {
            return false;
        }
        String normalized = " " + note.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ") + " ";
        return normalized.contains(" but ")
                || normalized.contains(" doesn't ")
                || normalized.contains(" does not ")
                || normalized.contains(" didn't ")
                || normalized.contains(" not work")
                || normalized.contains(" still ")
                || normalized.contains(" issue")
                || normalized.contains(" broken")
                || normalized.contains(" no change")
                || normalized.contains(" incomplete")
                || normalized.contains(" fails")
                || normalized.contains(" failed");
    }

    private static double horizontalDistance(Pos a, Pos b) {
        if (a == null || b == null) {
            return 0.0D;
        }
        double dx = a.x() - b.x();
        double dz = a.z() - b.z();
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static double distance(Pos a, Pos b) {
        if (a == null || b == null) {
            return Double.POSITIVE_INFINITY;
        }
        double dx = a.x() - b.x();
        double dy = a.y() - b.y();
        double dz = a.z() - b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String formatPos(Pos pos) {
        if (pos == null) {
            return "none";
        }
        return String.format(Locale.ROOT, "%.2f %.2f %.2f", pos.x(), pos.y(), pos.z());
    }

    private static List<TestStep> createCoreSteps() {
        List<TestStep> result = new ArrayList<>();
        result.add(new TestStep("movement", "Basic movement",
                "Walk at least five blocks. Watch for rubber-banding, falling through chunks, or delayed terrain.", AutoCheck.WALK_DISTANCE, null));
        result.add(new TestStep("movement-actions", "Sprint, jump, crouch and swim",
                "Sprint, jump, crouch/stand, and swim if water is available. Confirm each behaves normally.", AutoCheck.MANUAL, null));
        result.add(new TestStep("handoff", "Cross an Overworld shard boundary",
                "Remain in minecraft:overworld and cross into another Overworld shard. A cross-dimension authority can no longer pass this step.", AutoCheck.SHARD_HANDOFF, null));
        result.add(new TestStep("survival-blocks", "Survival place and break",
                "The suite has set Survival. Place a block, break it normally, verify item consumption/drops and no instant break.", AutoCheck.MANUAL, "survival"));
        result.add(new TestStep("creative-blocks", "Creative place and break",
                "The suite has set Creative. Place and instantly break blocks. Verify no survival drop/consumption behaviour.", AutoCheck.MANUAL, "creative"));
        result.add(new TestStep("adventure", "Adventure restrictions",
                "The suite has set Adventure. Verify ordinary blocks cannot be placed/broken, then test CanPlaceOn/CanDestroy items if available.", AutoCheck.MANUAL, "adventure"));
        result.add(new TestStep("spectator", "Spectator restrictions",
                "The suite has set Spectator. Verify flight works and block/entity attack, place and break actions are denied.", AutoCheck.MANUAL, "spectator"));
        result.add(new TestStep("chat", "Cross-shard chat",
                "With another player on another shard, send chat both ways and confirm formatting/delivery once.", AutoCheck.MANUAL, "creative"));
        result.add(new TestStep("commands", "Vanilla/Paper command routing",
                "Try a normal vanilla or Paper/plugin command through the gateway. Mark FAIL if it is unknown or never reaches authoritative Paper.", AutoCheck.MANUAL, "creative"));
        result.add(new TestStep("entities", "Entity visibility and attack",
                "Observe a mob near/across the shard boundary, attack it, kill it, and confirm movement, damage, death and cleanup.", AutoCheck.MANUAL, "survival"));
        result.add(new TestStep("items", "Item drop, pickup and stack merge",
                "Drop items, pick them up, and merge stacks near the boundary. Confirm no duplication or lingering fake item.", AutoCheck.MANUAL, "survival"));
        result.add(new TestStep("falling-blocks", "Falling blocks",
                "Place unsupported sand/gravel and confirm falling, landing and cross-client visibility.", AutoCheck.MANUAL, "creative"));
        result.add(new TestStep("stateful", "Stateful and multiblock blocks",
                "Test door/trapdoor open-close once per click, bed halves, reload/revisit, and persistence. Use PARTIAL for double animation or another remaining defect.", AutoCheck.MANUAL, "creative"));
        result.add(new TestStep("containers", "Containers and persistence",
                "Use a chest/barrel, shift-click items, have two players view if possible, close/reopen and verify persistence/sync.", AutoCheck.MANUAL, "creative"));
        result.add(new TestStep("item-damage", "Damaged item round-trip",
                "Damage a tool first, verify its durability bar changes, then move it through player/container/workstation paths and reconnect.", AutoCheck.MANUAL, "survival"));
        result.add(new TestStep("workstations", "Workstation sweep",
                "For crafting, furnace, brewing, stonecutter, smithing and anvil: verify input consumption, visible result/progress, output pickup, close/reopen state, and no duplicate action. Use PARTIAL if only some pass.", AutoCheck.MANUAL, "creative"));
        result.add(new TestStep("damage", "Health, food and damage",
                "In Survival, take mob/fire/fall damage, test armor reduction, lower hunger, consume food, and verify health/food/stack state remain authoritative.", AutoCheck.MANUAL, "survival"));
        result.add(new TestStep("death", "Death",
                "Die normally. The gateway will automatically observe the death event and advance.", AutoCheck.DEATH, "survival"));
        result.add(new TestStep("respawn", "Respawn",
                "Respawn after the previous death. The gateway will automatically observe the respawn event.", AutoCheck.RESPAWN, "survival"));
        result.add(new TestStep("bed", "Bed respawn",
                "Set a bed spawn, die and confirm bed respawn. Then obstruct/remove the bed and confirm configured spawn fallback.", AutoCheck.MANUAL, "survival"));
        result.add(new TestStep("reconnect", "Reconnect persistence",
                "Move to the exact location you want tested, then disconnect. The suite captures the disconnect position and validates the reconnect automatically.", AutoCheck.RECONNECT, null));
        result.add(new TestStep("offline-join", "Join while saved shard is offline/recovering",
                "Stop the shard owning your position, disconnect, reconnect while it is unavailable, then start it. The suite requires observing safe hold and exact release.", AutoCheck.SAFE_JOIN_RECOVERY, null));
        result.add(new TestStep("offline-live", "Shard offline and recovery while connected",
                "While connected near that shard, stop/start it. Confirm movement freezes safely, stale state clears, and authority/chunks recover without duplicates.", AutoCheck.MANUAL, null));
        return List.copyOf(result);
    }

    @Override
    public void close() {
        uiScheduler.shutdownNow();
        for (Session session : sessions.values()) {
            Player player = findOnlinePlayer(session.playerId);
            saveCheckpoint(session, player, "gateway-shutdown");
            if (player != null) {
                restoreMode(player, session);
            }
        }
        sessions.clear();
    }

    private static final class StepRuntime {
        private volatile long startedAtMillis;
        private volatile long completedAtMillis;
        private volatile CoreGameplayReport.StepState startState;
        private volatile CoreGameplayReport.StepState endState;
        private final Map<String, String> details = new ConcurrentHashMap<>();
    }

    private static final class Session {
        private final UUID playerId;
        private final String username;
        private final String originalGameMode;
        private final boolean originalAllowFlying;
        private final boolean originalFlying;
        private final Pos originalPosition;
        private final String originalShard;
        private final long startedAtMillis;
        private final Map<Integer, Result> results = new ConcurrentHashMap<>();
        private final Map<Integer, String> notes = new ConcurrentHashMap<>();
        private final Map<Integer, StepRuntime> stepRuntime = new ConcurrentHashMap<>();
        private volatile int index;
        private volatile boolean finished;
        private volatile boolean cancelled;
        private volatile long completedAtMillis;
        private volatile CoreGameplayReportStore.SavedReport lastSavedReport;
        private volatile long stepStartedAtMillis;
        private volatile Pos stepStartPosition;
        private volatile String stepStartShard;
        private volatile String stepStartDimension;
        private volatile boolean reconnectDisconnectSeen;
        private volatile Pos reconnectExpectedPosition;
        private volatile String reconnectExpectedDimension;
        private volatile String reconnectExpectedShard;
        private volatile String reconnectPersistedDescription = "";
        private volatile boolean safeJoinHoldObserved;
        private volatile String safeJoinHoldStatus = "";
        private volatile String lastNote = "";

        private Session(UUID playerId,
                        String username,
                        String originalGameMode,
                        boolean originalAllowFlying,
                        boolean originalFlying,
                        Pos originalPosition,
                        String originalShard,
                        long startedAtMillis) {
            this.playerId = playerId;
            this.username = username;
            this.originalGameMode = originalGameMode;
            this.originalAllowFlying = originalAllowFlying;
            this.originalFlying = originalFlying;
            this.originalPosition = originalPosition;
            this.originalShard = originalShard;
            this.startedAtMillis = startedAtMillis;
        }
    }
}
