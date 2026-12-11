package com.servermesh.gateway.server;

import net.minestom.server.listener.manager.PacketListenerManager;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.client.play.ClientWindowSlotStatePacket;
import net.minestom.server.network.packet.client.play.ClientRecipeBookSeenRecipePacket;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class SpecialMenuPacketBridgeTest {
    @Test void crafterAndRecipeSeenPacketsReachObserverWithoutReplacingNativeListeners() throws Exception {
        var manager = new PacketListenerManager();
        Field field = PacketListenerManager.class.getDeclaredField("listeners");
        field.setAccessible(true);
        Map<?, ?> play = ((Map<?, ?>[]) field.get(manager))[ConnectionState.PLAY.ordinal()];
        Object existing = play.get(ClientClickWindowPacket.class);
        assertNotNull(existing);
        MeshGatewayServer.registerOptionalSpecialMenuPacketBridges(manager);
        assertNotNull(play.get(ClientWindowSlotStatePacket.class));
        assertNotNull(play.get(ClientRecipeBookSeenRecipePacket.class));
        assertSame(existing, play.get(ClientClickWindowPacket.class));
        Object crafter = play.get(ClientWindowSlotStatePacket.class);
        MeshGatewayServer.registerOptionalSpecialMenuPacketBridges(manager);
        assertSame(crafter, play.get(ClientWindowSlotStatePacket.class));
    }
}
