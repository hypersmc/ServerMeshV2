package com.servermesh.gateway.test;

import com.servermesh.gateway.authority.AuthorityRouter;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.routing.RegionDirectory;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.minestom.server.MinecraftServer;
import net.minestom.server.entity.Player;
import net.minestom.server.network.packet.server.play.ParticlePacket;
import net.minestom.server.particle.Particle;
import net.minestom.server.timer.Task;
import net.minestom.server.timer.TaskSchedule;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Opt-in, client-only border particles. No world edits, collision or authority changes. */
public final class ShardBorderDebug implements AutoCloseable {
    private static final int RADIUS = 24;
    private static final int MAX_PARTICLES = 96;
    private final GatewayConfig config;
    private final RegionDirectory directory;
    private final PlayerDimensionManager dimensions;
    private final AuthorityRouter authority;
    private final Set<Player> enabled = ConcurrentHashMap.newKeySet();
    private final Map<String, List<ShardBorderGeometry.Edge>> edges = new ConcurrentHashMap<>();
    private Task task;

    public ShardBorderDebug(GatewayConfig config, RegionDirectory directory, PlayerDimensionManager dimensions,
                            AuthorityRouter authority) {
        this.config = config; this.directory = directory; this.dimensions = dimensions; this.authority = authority;
    }

    public void start() {
        if (config.shardBorderDebug) task = MinecraftServer.getSchedulerManager().buildTask(this::tick)
                .repeat(TaskSchedule.tick(10)).schedule();
    }

    public void command(Player player, String action) {
        if (!config.shardBorderDebug) {
            player.sendMessage(Component.text("Shard border debug is disabled in gateway.json."));
            return;
        }
        switch (action.toLowerCase(Locale.ROOT)) {
            case "off" -> { enabled.remove(player); player.sendMessage(Component.text("Shard border overlay off.")); }
            case "on", "toggle" -> {
                if (action.equalsIgnoreCase("toggle") && enabled.remove(player)) {
                    player.sendMessage(Component.text("Shard border overlay off.")); return;
                }
                if (!enabled.contains(player) && enabled.size() >= 16) {
                    player.sendMessage(Component.text("Shard border overlay is at its viewer limit.")); return;
                }
                enabled.add(player);
                player.sendMessage(Component.text("Shard border overlay on: cyan = shard seam, red = unowned edge."));
                where(player);
            }
            case "where" -> where(player);
            default -> player.sendMessage(Component.text("/sm border [on|off|where]"));
        }
    }

    private List<ShardBorderGeometry.Edge> edges(Player p) {
        String dimension = dimensions.dimension(p);
        return edges.computeIfAbsent(dimension, d -> ShardBorderGeometry.edges(directory, d));
    }

    private void where(Player p) {
        var pos = p.getPosition();
        String dimension = dimensions.dimension(p);
        String owner = directory.shards(dimension).stream().anyMatch(route -> route.bounds().containsBlock(pos.x(), pos.z()))
                ? directory.ownerForBlock(dimension,pos.x(),pos.z()).shardId() : "unowned";
        p.sendMessage(Component.text("Position owner=" + owner + " | live authority=" + authority.authorityShardId(p.getUuid())));
        var nearest = edges(p).stream().min(Comparator.comparingDouble(e -> e.distance(pos.x(),pos.z())));
        nearest.ifPresentOrElse(e -> p.sendMessage(Component.text("Nearest edge: " + e.description()
                + " | distance " + String.format(Locale.ROOT,"%.1f",e.distance(pos.x(),pos.z())) + " blocks")),
                () -> p.sendMessage(Component.text("No configured border in this dimension.")));
        edges(p).stream().filter(e -> !e.negative().equals("unowned") && !e.positive().equals("unowned"))
                .min(Comparator.comparingDouble(e -> e.distance(pos.x(),pos.z())))
                .filter(e -> nearest.isEmpty() || !e.equals(nearest.get()))
                .ifPresent(e -> p.sendMessage(Component.text("Nearest shard-to-shard seam: " + e.description()
                        + " | distance " + String.format(Locale.ROOT,"%.1f",e.distance(pos.x(),pos.z())) + " blocks")));
    }

    private void tick() {
        for (Player p : enabled) {
            if (!p.isOnline()) { enabled.remove(p); continue; }
            var pos = p.getPosition();
            int budget = MAX_PARTICLES;
            for (var edge : edges(p).stream().filter(e -> e.distance(pos.x(),pos.z()) <= RADIUS)
                    .sorted(Comparator.comparingDouble(e -> e.distance(pos.x(),pos.z()))).toList()) {
                double along = edge.xAxis() ? pos.z() : pos.x();
                double from = Math.max(edge.from(), Math.floor(along) - RADIUS);
                double to = Math.min(edge.to(), Math.floor(along) + RADIUS);
                var color = edge.negative().equals("unowned") || edge.positive().equals("unowned")
                        ? TextColor.color(0xff5555) : TextColor.color(0x55ffff);
                if (!(Particle.fromKey("minecraft:dust") instanceof Particle.Dust dust)) return;
                Particle particle = dust.withProperties(color, 1.4f);
                for (double t = from; t <= to && budget >= 3; t += 2) {
                    double x = edge.xAxis() ? edge.fixed() : t;
                    double z = edge.xAxis() ? t : edge.fixed();
                    for (int h = 0; h < 3; h++) {
                        p.sendPacket(new ParticlePacket(particle, x, pos.y() + h, z, 0,0,0,0,1));
                        budget--;
                    }
                }
                if (budget < 3) break;
            }
        }
    }

    public void untrack(Player p) { enabled.remove(p); }
    @Override public void close() { if (task != null) task.cancel(); enabled.clear(); }
}
