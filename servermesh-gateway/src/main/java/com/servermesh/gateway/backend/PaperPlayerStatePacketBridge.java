package com.servermesh.gateway.backend;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minestom.server.MinecraftServer;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.server.play.EntityAttributesPacket;
import net.minestom.server.network.packet.server.play.EntityEffectPacket;
import net.minestom.server.network.packet.server.play.EntityMetaDataPacket;
import net.minestom.server.network.packet.server.play.RemoveEntityEffectPacket;
import net.minestom.server.network.packet.server.play.SetCooldownPacket;
import net.minestom.server.network.packet.server.play.SetExperiencePacket;
import net.minestom.server.network.packet.server.play.StatisticsPacket;
import org.geysermc.mcprotocollib.protocol.codec.MinecraftPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundAwardStatsPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundCooldownPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundRemoveMobEffectPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundSetEntityDataPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundUpdateAttributesPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.ClientboundUpdateMobEffectPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.player.ClientboundSetExperiencePacket;

/**
 * Lossless Paper-to-frontend conversion for live player gameplay state.
 *
 * Paper's private connection uses a different numeric entity id from the public
 * Minestom player. Self-targeted effects and attributes are therefore rebuilt
 * with the frontend entity id before both protocol models pass through their
 * native 1.21.7 serializers.
 */
final class PaperPlayerStatePacketBridge {
    private PaperPlayerStatePacketBridge() {
    }

    static SetExperiencePacket toFrontend(ClientboundSetExperiencePacket packet) {
        return decodeFrontend(packet, SetExperiencePacket.SERIALIZER);
    }

    static EntityEffectPacket toFrontend(ClientboundUpdateMobEffectPacket packet, int frontendEntityId) {
        ClientboundUpdateMobEffectPacket remapped = new ClientboundUpdateMobEffectPacket(
                frontendEntityId,
                packet.getEffect(),
                packet.getAmplifier(),
                packet.getDuration(),
                packet.isAmbient(),
                packet.isShowParticles(),
                packet.isShowIcon(),
                packet.isBlend());
        return decodeFrontend(remapped, EntityEffectPacket.SERIALIZER);
    }

    static RemoveEntityEffectPacket toFrontend(ClientboundRemoveMobEffectPacket packet, int frontendEntityId) {
        ClientboundRemoveMobEffectPacket remapped = new ClientboundRemoveMobEffectPacket(
                frontendEntityId, packet.getEffect());
        return decodeFrontend(remapped, RemoveEntityEffectPacket.SERIALIZER);
    }

    static EntityMetaDataPacket toFrontend(ClientboundSetEntityDataPacket packet, int frontendEntityId) {
        ClientboundSetEntityDataPacket remapped = new ClientboundSetEntityDataPacket(
                frontendEntityId, packet.getMetadata());
        return decodeFrontend(remapped, EntityMetaDataPacket.SERIALIZER);
    }

    static EntityAttributesPacket toFrontend(ClientboundUpdateAttributesPacket packet, int frontendEntityId) {
        ClientboundUpdateAttributesPacket remapped = new ClientboundUpdateAttributesPacket(
                frontendEntityId, packet.getAttributes());
        return decodeFrontend(remapped, EntityAttributesPacket.SERIALIZER);
    }

    static SetCooldownPacket toFrontend(ClientboundCooldownPacket packet) {
        return decodeFrontend(packet, SetCooldownPacket.SERIALIZER);
    }

    static StatisticsPacket toFrontend(ClientboundAwardStatsPacket packet) {
        return decodeFrontend(packet, StatisticsPacket.SERIALIZER);
    }

    private static <T> T decodeFrontend(MinecraftPacket packet, NetworkBuffer.Type<T> serializer) {
        ByteBuf encoded = Unpooled.buffer();
        try {
            packet.serialize(encoded);
            int length = encoded.readableBytes();
            byte[] bytes = new byte[length];
            encoded.getBytes(encoded.readerIndex(), bytes);
            NetworkBuffer buffer = NetworkBuffer.wrap(bytes, 0, length, MinecraftServer.process());
            T decoded = serializer.read(buffer);
            if (buffer.readableBytes() != 0L) {
                throw new IllegalStateException("Minestom player-state packet decoder left "
                        + buffer.readableBytes() + " unread bytes for " + packet.getClass().getSimpleName());
            }
            return decoded;
        } finally {
            encoded.release();
        }
    }
}
