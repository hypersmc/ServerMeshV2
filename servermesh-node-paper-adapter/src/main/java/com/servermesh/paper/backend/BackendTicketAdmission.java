package com.servermesh.paper.backend;

/**
 * Admission policy for the private Paper Minecraft listener.
 * In real backend-player mode an ordinary offline-mode login must never
 * bypass ServerMesh's one-use synthetic ticket, even if its username does
 * not use the synthetic prefix.
 */
public final class BackendTicketAdmission {
    private BackendTicketAdmission() {}

    public static boolean rejectMissingTicket(boolean backendPlayerSessionsEnabled,
                                              boolean syntheticUsername) {
        return backendPlayerSessionsEnabled || syntheticUsername;
    }

    /** Never allow a player into private backend mode without a consumed ticket. */
    public static boolean rejectJoinWithoutAdmission(boolean backendPlayerSessionsEnabled) {
        return backendPlayerSessionsEnabled;
    }
}
