package com.servermesh.gateway.interaction;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static com.servermesh.gateway.interaction.ContainerAuthorityPolicy.Route.*;

class ContainerAuthorityPolicyTest {
    @Test void localPaperMenuOwnsBothInventories() {
        assertEquals(NATIVE, ContainerAuthorityPolicy.select(true, true, "west", "west", false));
    }
    @Test void remoteUnavailableAndDisabledRelayNeverOpenWritableShadow() {
        assertEquals(DENY, ContainerAuthorityPolicy.select(true, true, "west", "east", false));
        assertEquals(DENY, ContainerAuthorityPolicy.select(true, true, null, "west", false));
        assertEquals(DENY, ContainerAuthorityPolicy.select(true, false, "west", "west", false));
        assertEquals(DENY, ContainerAuthorityPolicy.select(true, true, "west", "west", true));
    }
    @Test void explicitLegacyModeRetainsItsOwnInventoryPath() {
        assertEquals(LEGACY, ContainerAuthorityPolicy.select(false, false, null, "west", false));
    }
}
