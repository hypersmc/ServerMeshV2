package com.servermesh.common.world;

/** Dimension-level environment, independent of player authority and backend session. */
public record WorldEnvironmentSnapshot(String dimension, long fullTime, boolean daylightCycle,
                                       boolean weatherCycle, boolean storm, boolean thunder,
                                       int weatherDuration, int thunderDuration, int clearWeatherDuration) {
    public WorldEnvironmentSnapshot {
        dimension = MeshDimension.normalize(dimension);
        if (weatherDuration < 0 || thunderDuration < 0 || clearWeatherDuration < 0)
            throw new IllegalArgumentException("negative weather duration");
    }

    /** Bounded extrapolation for short transport delays; no wall-clock synchronization needed. */
    public WorldEnvironmentSnapshot advance(int ticks) {
        int elapsed = Math.max(0, Math.min(60, ticks));
        return new WorldEnvironmentSnapshot(dimension, fullTime + (daylightCycle ? elapsed : 0),
                daylightCycle, weatherCycle, storm, thunder,
                weatherCycle ? Math.max(0, weatherDuration - elapsed) : weatherDuration,
                weatherCycle ? Math.max(0, thunderDuration - elapsed) : thunderDuration,
                weatherCycle ? Math.max(0, clearWeatherDuration - elapsed) : clearWeatherDuration);
    }

    public boolean needsTimeCorrection(long current) {
        if (!daylightCycle) return current != fullTime;
        return Math.abs((double)current - fullTime) > 4;
    }

    public static boolean timerDiffers(int current, int desired) {
        return Math.abs((long)current - desired) > 40 || ((current == 0) != (desired == 0));
    }
}
