package com.servermesh.gateway.test;

import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.routing.RegionDirectory;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/** Resolve actual ownership seams, including overlaps and inclusive negative bounds. */
final class ShardBorderGeometry {
    record Edge(boolean xAxis, long fixed, long from, long to, String negative, String positive) {
        double distance(double x, double z) {
            double along = xAxis ? z : x;
            double normal = xAxis ? x : z;
            double gap = along < from ? from - along : along > to ? along - to : 0;
            return Math.hypot(normal - fixed, gap);
        }
        String description() {
            return (xAxis ? "X=" : "Z=") + fixed + " (" + (xAxis ? "Z" : "X") + "=" + from + ".." + to
                    + ") " + negative + " | " + positive;
        }
    }

    static List<Edge> edges(RegionDirectory directory, String dimension) {
        List<ShardRoute> routes = directory.shards(dimension);
        if (routes.isEmpty()) return List.of();
        var xs = new TreeSet<Long>();
        var zs = new TreeSet<Long>();
        for (ShardRoute route : routes) {
            var b = route.bounds();
            xs.add((long)b.minX()); xs.add((long)b.maxX() + 1);
            zs.add((long)b.minZ()); zs.add((long)b.maxZ() + 1);
        }
        var result = new ArrayList<Edge>();
        addEdges(directory, dimension, routes, true, List.copyOf(xs), List.copyOf(zs), result);
        addEdges(directory, dimension, routes, false, List.copyOf(zs), List.copyOf(xs), result);
        return List.copyOf(result);
    }

    private static void addEdges(RegionDirectory directory, String dimension, List<ShardRoute> routes,
                                 boolean xAxis, List<Long> normal, List<Long> along, List<Edge> result) {
        for (long fixed : normal) {
            for (int i = 0; i + 1 < along.size(); i++) {
                long from = along.get(i), to = along.get(i + 1);
                double mid = from + (to - from) / 2.0;
                String negative = owner(directory, dimension, routes, xAxis ? fixed - .5 : mid, xAxis ? mid : fixed - .5);
                String positive = owner(directory, dimension, routes, xAxis ? fixed + .5 : mid, xAxis ? mid : fixed + .5);
                if (negative.equals(positive)) continue;
                result.add(new Edge(xAxis, fixed, from, to, negative, positive));
            }
        }
    }

    private static String owner(RegionDirectory directory, String dimension, List<ShardRoute> routes, double x, double z) {
        if (x < Integer.MIN_VALUE || x >= (double)Integer.MAX_VALUE + 1
                || z < Integer.MIN_VALUE || z >= (double)Integer.MAX_VALUE + 1) return "unowned";
        if (routes.stream().noneMatch(r -> r.bounds().containsBlock(x, z))) return "unowned";
        return directory.ownerForBlock(dimension, x, z).shardId();
    }
}
