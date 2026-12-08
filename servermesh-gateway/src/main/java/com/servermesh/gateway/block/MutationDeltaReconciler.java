package com.servermesh.gateway.block;

import com.servermesh.common.world.BlockDelta;
import com.servermesh.common.world.MeshDimension;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Only the target and its immediate structure neighbours may be reconciled by an RPC. */
final class MutationDeltaReconciler {
    private record Position(int x, int y, int z) {}

    static Optional<List<BlockDelta>> validate(String shard, String dimension, int x, int y, int z,
                                                 List<BlockDelta> states) {
        if (shard == null || states == null || states.isEmpty() || states.size() > 7) return Optional.empty();
        Set<Position> seen = new HashSet<>();
        Position origin = new Position(x, y, z);
        for (BlockDelta delta : states) {
            if (delta == null || !shard.equals(delta.shardId())
                    || !MeshDimension.normalize(dimension).equals(delta.dimension())
                    || delta.sequence() <= 0 || delta.block() == null || delta.block().isBlank()
                    || delta.y() < -64 || delta.y() > 319) return Optional.empty();
            long distance = Math.abs((long) delta.blockX() - x) + Math.abs((long) delta.y() - y)
                    + Math.abs((long) delta.blockZ() - z);
            if (distance > 1 || !seen.add(new Position(delta.blockX(), delta.y(), delta.blockZ()))) return Optional.empty();
        }
        return seen.contains(origin) ? Optional.of(List.copyOf(states)) : Optional.empty();
    }
}
