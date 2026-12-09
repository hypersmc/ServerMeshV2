package com.servermesh.common.world;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorldEnvironmentSnapshotTest {
    @Test void runningClockAndWeatherTimersAdvanceWithoutWallClock() {
        var state = new WorldEnvironmentSnapshot("minecraft:overworld", 18000, true, true, true, true, 200, 300, 0);
        var next = state.advance(20);
        assertEquals(18020, next.fullTime());
        assertEquals(180, next.weatherDuration());
        assertEquals(280, next.thunderDuration());
        assertEquals(0, next.clearWeatherDuration());
        assertTrue(next.storm());
        assertTrue(next.thunder());
        assertEquals(18060, state.advance(500).fullTime());
    }

    @Test void frozenCyclesStayFrozenAndSmallClockDriftDoesNotCauseJitter() {
        var frozen = new WorldEnvironmentSnapshot("minecraft:overworld", 6000, false, false, false, false, 200, 300, 400);
        assertEquals(frozen, frozen.advance(20));
        assertTrue(frozen.needsTimeCorrection(6001));
        var running = new WorldEnvironmentSnapshot("minecraft:overworld", 6000, true, true, false, false, 0, 0, 0);
        assertFalse(running.needsTimeCorrection(6004));
        assertTrue(running.needsTimeCorrection(6005));
        assertTrue(WorldEnvironmentSnapshot.timerDiffers(0, 1));
        assertFalse(WorldEnvironmentSnapshot.timerDiffers(100, 120));
        assertTrue(WorldEnvironmentSnapshot.timerDiffers(100, 141));
    }
}
