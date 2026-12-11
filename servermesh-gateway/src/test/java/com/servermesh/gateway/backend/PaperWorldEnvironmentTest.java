package com.servermesh.gateway.backend;

import net.minestom.server.network.packet.server.play.ChangeGameStatePacket;
import net.minestom.server.network.packet.server.play.TimeUpdatePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundSetTimePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundGameEventPacket;
import org.geysermc.mcprotocollib.protocol.data.game.level.notify.GameEvent;
import org.geysermc.mcprotocollib.protocol.data.game.level.notify.RainStrengthValue;
import org.geysermc.mcprotocollib.protocol.data.game.level.notify.ThunderStrengthValue;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PaperWorldEnvironmentTest {
    @Test void frozenDaylightDoesNotAdvanceOnActivation() {
        var env = new PaperWorldEnvironment();
        assertEquals(new TimeUpdatePacket(100, 18000, false),
                env.accept(new ClientboundSetTimePacket(100, 18000, false)));
        var cached = (TimeUpdatePacket) env.snapshot().getFirst();
        assertEquals(18000, cached.timeOfDay());
        assertFalse(cached.tickDayTime());
    }

    @Test void standbyWeatherCacheIsReplayedAsCompleteState() {
        var env = new PaperWorldEnvironment();
        env.accept(new ClientboundGameEventPacket(GameEvent.START_RAINING, null));
        env.accept(new ClientboundGameEventPacket(GameEvent.RAIN_LEVEL_CHANGE, new RainStrengthValue(.6f)));
        env.accept(new ClientboundGameEventPacket(GameEvent.THUNDER_LEVEL_CHANGE, new ThunderStrengthValue(.3f)));
        var packets = env.snapshot();
        assertEquals(new ChangeGameStatePacket(ChangeGameStatePacket.Reason.BEGIN_RAINING, 0), packets.get(0));
        assertEquals(new ChangeGameStatePacket(ChangeGameStatePacket.Reason.RAIN_LEVEL_CHANGE, .6f), packets.get(1));
        assertEquals(new ChangeGameStatePacket(ChangeGameStatePacket.Reason.THUNDER_LEVEL_CHANGE, .3f), packets.get(2));
        env.accept(new ClientboundGameEventPacket(GameEvent.STOP_RAINING, null));
        assertEquals(new ChangeGameStatePacket(ChangeGameStatePacket.Reason.END_RAINING, 0), env.snapshot().get(0));
    }
}
