package com.servermesh.gateway.interaction;

import java.util.LinkedHashMap;
import java.util.function.IntConsumer;

/** Cumulative ACKs may only advance past completed, registered client actions. */
final class PredictionAcknowledgements {
    private enum State { REGISTERED, DEFERRED, COMPLETE }
    private final LinkedHashMap<Integer, State> pending = new LinkedHashMap<>();
    private int highestSeen = -1;

    synchronized boolean isFull() { return pending.size() >= 4096; }

    synchronized boolean begin(int sequence) {
        if (sequence < 0 || sequence <= highestSeen) return false;
        highestSeen = sequence;
        pending.put(sequence, State.REGISTERED);
        return true;
    }

    synchronized void defer(int sequence) {
        if (pending.get(sequence) == State.REGISTERED) pending.put(sequence, State.DEFERRED);
    }

    synchronized void finishSynchronous(int sequence, IntConsumer sendAck) {
        if (pending.get(sequence) == State.REGISTERED) complete(sequence, sendAck);
    }

    synchronized void complete(int sequence, IntConsumer sendAck) {
        if (!pending.containsKey(sequence)) return;
        pending.put(sequence, State.COMPLETE);
        Integer last = null;
        var iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
            var next = iterator.next();
            if (next.getValue() != State.COMPLETE) break;
            last = next.getKey();
            iterator.remove();
        }
        // Keep the emission under the same lock so concurrent completions
        // cannot send a lower ACK after a higher one.
        if (last != null) sendAck.accept(last);
    }
}
