package com.servermesh.gateway.block;

import com.servermesh.common.world.BlockDelta;
import com.servermesh.common.world.MeshDimension;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Validates a compact, two-half authoritative Paper door result before it can
 * clear a client prediction. Never trust a malformed or cross-shard RPC reply
 * to update unrelated coordinates.
 */
public final class DoorDeltaReconciler {
    private DoorDeltaReconciler() {}

    public static Optional<List<BlockDelta>> validate(String expectedShard,
                                                      String expectedDimension,
                                                      int x, int lowerY, int z,
                                                      List<BlockDelta> candidates) {
        if (candidates == null || candidates.size() != 2) return Optional.empty();
        String normalized = MeshDimension.normalize(expectedDimension);
        BlockDelta upper = null, lower = null;
        for (BlockDelta delta : candidates) {
            if (delta == null || !expectedShard.equals(delta.shardId())
                    || !normalized.equals(delta.dimension())
                    || delta.blockX() != x || delta.blockZ() != z
                    || delta.sequence() <= 0L || delta.block() == null) {
                return Optional.empty();
            }
            String state = delta.block().toLowerCase(Locale.ROOT);
            if (!state.contains("_door[") || state.contains("_trapdoor[")) return Optional.empty();
            if (delta.y() == lowerY && containsProperty(state, "half=lower")) {
                if (lower != null) return Optional.empty();
                lower = delta;
            } else if (delta.y() == lowerY + 1
                    && (containsProperty(state, "half=upper") || containsProperty(state, "half=top"))) {
                if (upper != null) return Optional.empty();
                upper = delta;
            } else {
                return Optional.empty();
            }
        }
        if (upper == null || lower == null) return Optional.empty();
        if (containsProperty(upper.block(), "open=true") != containsProperty(lower.block(), "open=true")
                || containsProperty(upper.block(), "open=false") != containsProperty(lower.block(), "open=false")) {
            return Optional.empty();
        }
        return Optional.of(List.of(upper, lower));
    }

    private static boolean containsProperty(String state, String property) {
        String s = state.toLowerCase(Locale.ROOT);
        // Block state properties are comma/]-delimited, not arbitrary substrings.
        return s.contains("[" + property + ",") || s.contains("," + property + ",")
                || s.contains("," + property + "]") || s.contains("[" + property + "]");
    }
}
