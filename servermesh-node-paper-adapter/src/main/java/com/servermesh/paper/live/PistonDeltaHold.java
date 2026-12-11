package com.servermesh.paper.live;

import java.util.HashMap;
import java.util.Map;
import java.util.Collection;

/** Main-thread-only, generation-fenced hold for transient piston coordinates. */
final class PistonDeltaHold<T> {
    private final Map<T, Long> positions = new HashMap<>();
    private long generation;

    long begin(Collection<T> affected) {
        long next = ++generation;
        for (T position : affected) positions.put(position, next);
        return next;
    }

    boolean isHeld(T position) {
        return positions.containsKey(position);
    }

    boolean isCurrent(T position, long expected) {
        return Long.valueOf(expected).equals(positions.get(position));
    }

    boolean release(T position, long expected) {
        return positions.remove(position, expected);
    }
}
