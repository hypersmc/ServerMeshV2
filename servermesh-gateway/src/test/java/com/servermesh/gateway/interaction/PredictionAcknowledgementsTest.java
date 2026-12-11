package com.servermesh.gateway.interaction;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class PredictionAcknowledgementsTest {
    @Test void laterImmediateAckCannotClearEarlierPrediction() {
        var tracker = new PredictionAcknowledgements();
        var acks = new ArrayList<Integer>();
        assertTrue(tracker.begin(2));
        tracker.defer(2);
        tracker.finishSynchronous(2, acks::add);
        assertTrue(tracker.begin(5));
        tracker.finishSynchronous(5, acks::add);
        assertTrue(acks.isEmpty());
        tracker.complete(2, acks::add);
        assertEquals(List.of(5), acks);
    }

    @Test void reorderedResponsesAndDuplicateCompletions() {
        var tracker = new PredictionAcknowledgements();
        var acks = new ArrayList<Integer>();
        assertTrue(tracker.begin(10));
        tracker.defer(10);
        assertTrue(tracker.begin(11));
        tracker.defer(11);
        tracker.complete(11, acks::add);
        assertTrue(acks.isEmpty());
        tracker.complete(10, acks::add);
        tracker.complete(11, acks::add);
        assertFalse(tracker.begin(11));
        assertEquals(List.of(11), acks);
    }

    @Test void immediateAndDeferredActionsAdvanceSeparately() {
        var tracker = new PredictionAcknowledgements();
        var acks = new ArrayList<Integer>();
        tracker.begin(1);
        tracker.finishSynchronous(1, acks::add);
        tracker.begin(2);
        tracker.defer(2);
        tracker.begin(3);
        tracker.defer(3);
        tracker.complete(2, acks::add);
        tracker.complete(3, acks::add);
        assertEquals(List.of(1,2,3), acks);
    }
}
