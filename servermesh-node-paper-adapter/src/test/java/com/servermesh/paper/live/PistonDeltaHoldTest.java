package com.servermesh.paper.live;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class PistonDeltaHoldTest {
    @Test void onlyAffectedPositionsAreHeld() {
        var hold = new PistonDeltaHold<String>();
        long first = hold.begin(List.of("base", "head", "destination"));
        assertTrue(hold.isHeld("base"));
        assertTrue(hold.isHeld("destination"));
        assertFalse(hold.isHeld("lever"));
        assertTrue(hold.release("base", first));
        assertFalse(hold.isHeld("base"));
    }

    @Test void olderCompletionCannotReleaseOverlappingNewMotion() {
        var hold = new PistonDeltaHold<String>();
        long extend = hold.begin(List.of("base", "head", "destination"));
        long retract = hold.begin(List.of("base", "head"));
        assertFalse(hold.isCurrent("base", extend));
        assertFalse(hold.release("base", extend));
        assertTrue(hold.isHeld("base"));
        assertTrue(hold.release("destination", extend));
        assertTrue(hold.release("base", retract));
        assertFalse(hold.isHeld("base"));
        assertTrue(hold.release("head", retract));
    }
}
