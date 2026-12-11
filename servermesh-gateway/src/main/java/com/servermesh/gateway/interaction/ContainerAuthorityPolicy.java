package com.servermesh.gateway.interaction;

/** Never split a real Paper player's inventory and a writable virtual container. */
final class ContainerAuthorityPolicy {
    enum Route { NATIVE, DENY, LEGACY }
    private ContainerAuthorityPolicy() {}

    static Route select(boolean paperInventoryRequired, boolean relayEnabled, String activeShard,
                        String owner, boolean throughPortal) {
        if (!paperInventoryRequired) return Route.LEGACY;
        return relayEnabled && !throughPortal && activeShard != null && activeShard.equals(owner)
                ? Route.NATIVE : Route.DENY;
    }
}
