package com.servermesh.gateway.player;

import java.util.Set;

/**
 * Packet policy used while a player is isolated in the gateway authority-hold instance.
 *
 * <p>The hold must never cancel transport/control acknowledgements needed by Minestom to finish
 * first spawn and continue chunk streaming. Only packets that can mutate gameplay state are denied.
 * Unknown packets deliberately pass through so a future protocol acknowledgement cannot be broken
 * by an outdated allowlist.</p>
 */
final class PlayerHoldPacketPolicy {
    private static final Set<String> CRITICAL_PROTOCOL_PACKETS = Set.of(
            "ClientChunkBatchReceivedPacket",
            "ClientTeleportConfirmPacket",
            "ClientPlayerLoadedPacket",
            "ClientConfigurationAckPacket"
    );

    private static final Set<String> BLOCKED_GAMEPLAY_PACKETS = Set.of(
            "ClientPlayerBlockPlacementPacket",
            "ClientPlayerActionPacket",
            "ClientPlayerDiggingPacket",
            "ClientUseItemPacket",
            "ClientInteractEntityPacket",
            "ClientAttackPacket",
            "ClientClickWindowPacket",
            "ClientClickWindowButtonPacket",
            "ClientCreativeInventoryActionPacket",
            "ClientPlaceRecipePacket",
            "ClientNameItemPacket",
            "ClientSetBeaconEffectPacket",
            "ClientEditBookPacket",
            "ClientUpdateSignPacket",
            "ClientPickItemFromBlockPacket",
            "ClientPickItemFromEntityPacket",
            "ClientSpectatorActionPacket",
            "ClientTeleportToEntityPacket",
            "ClientChangeGameModePacket",
            "ClientPlayerAbilitiesPacket",
            "ClientVehicleMovePacket",
            "ClientSteerBoatPacket",
            "ClientHeldItemChangePacket",
            "ClientSelectBundleItemPacket",
            "ClientCustomClickActionPacket",
            "ClientSetGameRulesPacket",
            "ClientAnimationPacket",
            "ClientSwingArmPacket",
            "ClientEntityActionPacket",
            "ClientPlayerCommandPacket",
            "ClientInputPacket"
    );

    private PlayerHoldPacketPolicy() {
    }

    static Decision classify(String packetSimpleName) {
        if (packetSimpleName == null || packetSimpleName.isBlank()) {
            return Decision.PASS_OTHER;
        }
        if (CRITICAL_PROTOCOL_PACKETS.contains(packetSimpleName)) {
            return Decision.PASS_PROTOCOL;
        }
        if (BLOCKED_GAMEPLAY_PACKETS.contains(packetSimpleName)) {
            return Decision.BLOCK_GAMEPLAY;
        }
        return Decision.PASS_OTHER;
    }

    static String protocolLabel(String packetSimpleName) {
        return switch (packetSimpleName) {
            case "ClientChunkBatchReceivedPacket" -> "chunk-batch-received";
            case "ClientTeleportConfirmPacket" -> "teleport-confirmed";
            case "ClientPlayerLoadedPacket" -> "player-loaded";
            case "ClientConfigurationAckPacket" -> "configuration-acknowledged";
            default -> packetSimpleName;
        };
    }

    enum Decision {
        PASS_PROTOCOL,
        BLOCK_GAMEPLAY,
        PASS_OTHER
    }
}
