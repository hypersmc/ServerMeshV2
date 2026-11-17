package com.servermesh.common.workstation;

import com.servermesh.common.blockentity.BlockEntityItemSnapshot;

/**
 * Response for Paper-authoritative workstation evaluation/transactions.
 */
public record WorkstationActionResponse(
        boolean ok,
        String message,
        WorkstationSnapshot snapshot,
        BlockEntityItemSnapshot takenItem
) {
    public static WorkstationActionResponse ok(WorkstationSnapshot snapshot) {
        return new WorkstationActionResponse(true, "ok", snapshot, null);
    }

    public static WorkstationActionResponse ok(WorkstationSnapshot snapshot, BlockEntityItemSnapshot takenItem) {
        return new WorkstationActionResponse(true, "ok", snapshot, takenItem);
    }

    public static WorkstationActionResponse fail(String message, WorkstationSnapshot snapshot) {
        return new WorkstationActionResponse(false, message == null ? "failed" : message, snapshot, null);
    }
}
