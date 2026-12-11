package com.servermesh.gateway.backend;

import net.minestom.server.network.packet.server.ServerPacket;
import net.minestom.server.network.packet.server.play.ChangeGameStatePacket;
import net.minestom.server.network.packet.server.play.TimeUpdatePacket;
import org.geysermc.mcprotocollib.network.packet.Packet;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundGameEventPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundSetTimePacket;
import org.geysermc.mcprotocollib.protocol.data.game.level.notify.RainStrengthValue;
import org.geysermc.mcprotocollib.protocol.data.game.level.notify.ThunderStrengthValue;

import java.util.ArrayList;
import java.util.List;

import static net.minestom.server.network.packet.server.play.ChangeGameStatePacket.Reason.*;

/** Per-session environment cache; callers serialize capture and relay under this object's lock. */
final class PaperWorldEnvironment {
    private TimeUpdatePacket time;
    private long timeReceivedNanos;
    private boolean raining;
    private float rain;
    private float thunder;

    ServerPacket.Play accept(Packet packet) {
        if (packet instanceof ClientboundSetTimePacket p) {
            time = new TimeUpdatePacket(p.getGameTime(), p.getDayTime(), p.isTickDayTime());
            timeReceivedNanos = System.nanoTime();
            return time;
        }
        if (!(packet instanceof ClientboundGameEventPacket p)) return null;
        return switch (p.getNotification()) {
            case START_RAINING -> {
                raining = true;
                rain = 1;
                yield new ChangeGameStatePacket(BEGIN_RAINING, 0);
            }
            case STOP_RAINING -> {
                raining = false;
                rain = 0;
                yield new ChangeGameStatePacket(END_RAINING, 0);
            }
            case RAIN_LEVEL_CHANGE -> {
                if (!(p.getValue() instanceof RainStrengthValue v)) yield null;
                rain = strength(v.getStrength());
                yield new ChangeGameStatePacket(RAIN_LEVEL_CHANGE, rain);
            }
            case THUNDER_LEVEL_CHANGE -> {
                if (!(p.getValue() instanceof ThunderStrengthValue v)) yield null;
                thunder = strength(v.getStrength());
                yield new ChangeGameStatePacket(THUNDER_LEVEL_CHANGE, thunder);
            }
            default -> null;
        };
    }

    private static float strength(float v) {
        return Float.isFinite(v) ? Math.max(0, Math.min(1, v)) : 0;
    }

    List<ServerPacket.Play> snapshot() {
        var packets = new ArrayList<ServerPacket.Play>(4);
        if (time != null) {
            // A prepared session can sit between time packets. Advance only a bounded
            // estimate (20 TPS), and never advance frozen daylight.
            long ticks = Math.min(20, Math.max(0, (System.nanoTime() - timeReceivedNanos) / 50_000_000L));
            packets.add(new TimeUpdatePacket(time.worldAge() + ticks,
                    time.timeOfDay() + (time.tickDayTime() ? ticks : 0), time.tickDayTime()));
        }
        packets.add(new ChangeGameStatePacket(raining ? BEGIN_RAINING : END_RAINING, 0));
        packets.add(new ChangeGameStatePacket(RAIN_LEVEL_CHANGE, rain));
        packets.add(new ChangeGameStatePacket(THUNDER_LEVEL_CHANGE, thunder));
        return List.copyOf(packets);
    }
}
