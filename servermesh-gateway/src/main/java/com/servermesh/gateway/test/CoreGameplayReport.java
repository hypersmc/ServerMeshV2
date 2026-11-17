package com.servermesh.gateway.test;

import java.util.List;
import java.util.Map;

/** Structured representation of one guided ServerMesh gameplay validation run. */
public record CoreGameplayReport(
        int schemaVersion,
        String suite,
        String suiteVersion,
        String playerId,
        String username,
        long startedAtMillis,
        long updatedAtMillis,
        Long completedAtMillis,
        boolean finished,
        boolean cancelled,
        String checkpointReason,
        int currentStepNumber,
        int totalSteps,
        Counts counts,
        RuntimeState runtime,
        List<Step> steps
) {
    public record Counts(int passed, int partial, int failed, int skipped, int pending) {
    }

    public record Position(double x, double y, double z, float yaw, float pitch) {
    }

    public record RuntimeState(
            String dimension,
            String authorityShard,
            String authorityDimension,
            Position position,
            String persistedState,
            String safeJoinStatus
    ) {
    }

    public record StepState(
            String dimension,
            String authorityShard,
            String authorityDimension,
            Position position,
            String gameMode,
            String persistedState,
            String safeJoinStatus
    ) {
    }

    public record Step(
            int number,
            String id,
            String title,
            String instruction,
            String autoCheck,
            String forcedGameMode,
            String result,
            String note,
            Long startedAtMillis,
            Long completedAtMillis,
            StepState startState,
            StepState endState,
            Map<String, String> details
    ) {
    }
}
