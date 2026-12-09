package com.servermesh.gateway.world;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.common.world.WorldEnvironmentSnapshot;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Weather;
import net.minestom.server.timer.Task;
import net.minestom.server.timer.TaskSchedule;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** One fixed environment authority per dimension, independent of player handoffs. */
public final class MeshWorldEnvironment implements AutoCloseable {
    private static final long SAMPLE_INTERVAL_MS = 1000;
    private static final long MAX_SAMPLE_AGE_NANOS = 3_000_000_000L;
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final MeshNodeClient client;
    private final ShardHealthMonitor health;
    private final GatewayDimensionInstances instances;
    private final Map<String, DimensionState> dimensions = new LinkedHashMap<>();
    private ScheduledExecutorService executor;
    private Task renderTask;

    private record Sample(WorldEnvironmentSnapshot snapshot, long observedNanos) {
        WorldEnvironmentSnapshot current(long now) {
            return snapshot.advance((int)Math.min(60, Math.max(0, (now - observedNanos) / 50_000_000L)));
        }
    }

    private static final class DimensionState {
        final ShardRoute leader;
        final List<ShardRoute> followers;
        volatile Sample latest;
        // Only the Minestom scheduler accesses render state.
        Sample rendered;
        Set<Player> previousViewers = Set.of();
        Weather lastWeather;
        boolean sourceUnavailable;
        final Set<String> failedFollowers = new HashSet<>();

        DimensionState(ShardRoute leader, List<ShardRoute> followers) {
            this.leader = leader;
            this.followers = followers;
        }
    }

    public MeshWorldEnvironment(GatewayConfig config, RegionDirectory directory, MeshNodeClient client,
                                ShardHealthMonitor health, GatewayDimensionInstances instances) {
        this.config = config;
        this.directory = directory;
        this.client = client;
        this.health = health;
        this.instances = instances;
    }

    static ShardRoute selectLeader(List<ShardRoute> routes, String configured) {
        if (routes.isEmpty()) throw new IllegalArgumentException("No environment routes");
        if (configured == null || configured.isBlank()) return routes.getFirst();
        return routes.stream().filter(r -> configured.equals(r.shardId())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Invalid environment leader " + configured
                        + " for dimension " + routes.getFirst().dimension()));
    }

    public void start() {
        if (!config.worldEnvironmentSyncEnabled || executor != null) return;
        for (String dimension : directory.shards().stream().map(ShardRoute::dimension).distinct().toList()) {
            List<ShardRoute> routes = directory.shards(dimension);
            String preferred = config.worldEnvironmentLeaders == null ? null : config.worldEnvironmentLeaders.get(dimension);
            ShardRoute leader = selectLeader(routes, preferred);
            dimensions.put(dimension, new DimensionState(leader,
                    routes.stream().filter(r -> !r.shardId().equals(leader.shardId())).toList()));
            System.out.printf("[gateway] world environment dimension=%s leader=%s followers=%d%n",
                    dimension, leader.shardId(), dimensions.get(dimension).followers.size());
        }
        executor = Executors.newScheduledThreadPool(Math.max(1, Math.min(8, dimensions.size())), runnable -> {
            Thread thread = new Thread(runnable, "servermesh-world-environment");
            thread.setDaemon(true);
            return thread;
        });
        dimensions.forEach((dimension, state) -> executor.scheduleWithFixedDelay(
                () -> poll(dimension, state), 0, SAMPLE_INTERVAL_MS, TimeUnit.MILLISECONDS));
        renderTask = MinecraftServer.getSchedulerManager().buildTask(this::render)
                .repeat(TaskSchedule.tick(5)).schedule();
    }

    private void poll(String dimension, DimensionState state) {
        try {
            if (!health.isOnline(state.leader.shardId())) {
                sourceFailed(state, "source offline");
                return;
            }
            long started = System.nanoTime();
            WorldEnvironmentSnapshot snapshot = client.worldEnvironment(state.leader);
            long received = System.nanoTime();
            if (snapshot == null || !dimension.equals(snapshot.dimension())) {
                sourceFailed(state, "invalid source dimension");
                return;
            }
            // Approximate capture time using half the round trip, capped at five ticks.
            long observed = received - Math.min(250_000_000L, (received - started) / 2);
            Sample sample = new Sample(snapshot, observed);
            state.latest = sample;
            if (state.sourceUnavailable) {
                System.out.printf("[gateway] world environment source restored %s%n", state.leader.shardId());
                state.sourceUnavailable = false;
            }
            for (ShardRoute follower : state.followers) {
                if (Thread.currentThread().isInterrupted()) return;
                if (!health.isOnline(follower.shardId())) continue;
                long now = System.nanoTime();
                if (now - observed > MAX_SAMPLE_AGE_NANOS) break;
                try {
                    var ack = client.applyWorldEnvironment(follower, sample.current(now));
                    if (ack == null || !ack.ok()) followerFailed(state, follower, ack == null ? "missing ACK" : ack.message());
                    else if (state.failedFollowers.remove(follower.shardId())) {
                        System.out.printf("[gateway] world environment follower restored %s%n", follower.shardId());
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception e) {
                    followerFailed(state, follower, e.getMessage());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            sourceFailed(state, e.getMessage());
        }
    }

    private static void sourceFailed(DimensionState state, String reason) {
        if (!state.sourceUnavailable) {
            System.err.printf("[gateway] world environment source unavailable %s: %s; retaining last view, no follower writes%n",
                    state.leader.shardId(), reason);
            state.sourceUnavailable = true;
        }
    }

    private static void followerFailed(DimensionState state, ShardRoute follower, String reason) {
        if (state.failedFollowers.add(follower.shardId())) {
            System.err.printf("[gateway] world environment follower %s not synchronized: %s%n", follower.shardId(), reason);
        }
    }

    private void render() {
        for (var entry : dimensions.entrySet()) {
            try {
                renderDimension(entry.getKey(), entry.getValue());
            } catch (Exception e) {
                System.err.printf("[gateway] world environment display failed dimension=%s: %s%n", entry.getKey(), e.getMessage());
            }
        }
    }

    private void renderDimension(String dimension, DimensionState state) {
        var instance = instances.instance(dimension);
        Sample sample = state.latest;
        Set<Player> viewers = new HashSet<>(instance.getPlayers());
        if (sample != null && sample != state.rendered) {
            WorldEnvironmentSnapshot desired = sample.current(System.nanoTime());
            int rate = desired.daylightCycle() ? 1 : 0;
            boolean rateChanged = instance.getTimeRate() != rate;
            instance.setTimeRate(rate);
            if (state.rendered == null || rateChanged || desired.needsTimeCorrection(instance.getTime())) {
                instance.setTime(desired.fullTime());
            }
            Weather weather = new Weather(desired.storm() ? 1 : 0, desired.thunder() ? 1 : 0);
            if (!weather.equals(state.lastWeather)) {
                // Transition only on actual changes. Never restart a transition on a handoff.
                instance.setWeather(weather, 100);
                state.lastWeather = weather;
            }
            state.rendered = sample;
        }
        if (state.lastWeather != null) {
            for (Player viewer : viewers) {
                if (!state.previousViewers.contains(viewer)) {
                    viewer.sendPacket(instance.createTimePacket());
                    for (var packet : state.lastWeather.createWeatherPackets()) viewer.sendPacket(packet);
                }
            }
        }
        state.previousViewers = viewers;
    }

    @Override public void close() {
        if (renderTask != null) renderTask.cancel();
        if (executor != null) executor.shutdownNow();
    }
}
