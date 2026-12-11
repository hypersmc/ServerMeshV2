package com.servermesh.paper.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackendTicketAdmissionTest {
    @Test
    void privateBackendRejectsEveryUnticketedUsername() {
        assertTrue(BackendTicketAdmission.rejectMissingTicket(true, false),
                "ordinary direct offline-mode usernames must not bypass ticket verification");
        assertTrue(BackendTicketAdmission.rejectMissingTicket(true, true));
        assertTrue(BackendTicketAdmission.rejectJoinWithoutAdmission(true),
                "no PlayerJoinEvent admission without a ticket");
    }

    @Test
    void standalonePaperModeAllowsOrdinaryLoginsOnly() {
        assertFalse(BackendTicketAdmission.rejectMissingTicket(false, false));
        assertTrue(BackendTicketAdmission.rejectMissingTicket(false, true),
                "synthetic ServerMesh names must still be protected");
        assertFalse(BackendTicketAdmission.rejectJoinWithoutAdmission(false));
    }
}
