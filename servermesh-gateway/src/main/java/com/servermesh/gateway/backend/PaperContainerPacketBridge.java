package com.servermesh.gateway.backend;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minestom.server.MinecraftServer;
import net.minestom.server.network.NetworkBuffer;
import net.minestom.server.network.packet.client.play.ClientClickWindowButtonPacket;
import net.minestom.server.network.packet.client.play.ClientCreativeInventoryActionPacket;
import net.minestom.server.network.packet.client.play.ClientHeldItemChangePacket;
import net.minestom.server.network.packet.client.play.ClientClickWindowPacket;
import net.minestom.server.network.packet.client.play.ClientCloseWindowPacket;
import net.minestom.server.network.packet.client.play.ClientNameItemPacket;
import net.minestom.server.network.packet.client.play.ClientPlaceRecipePacket;
import net.minestom.server.network.packet.client.play.ClientPlayerDiggingPacket;
import net.minestom.server.network.packet.client.play.ClientPlayerBlockPlacementPacket;
import net.minestom.server.network.packet.server.play.CloseWindowPacket;
import net.minestom.server.network.packet.server.play.HeldItemChangePacket;
import net.minestom.server.network.packet.server.play.OpenWindowPacket;
import net.minestom.server.network.packet.server.play.SetCursorItemPacket;
import net.minestom.server.network.packet.server.play.SetPlayerInventorySlotPacket;
import net.minestom.server.network.packet.server.play.SetSlotPacket;
import net.minestom.server.network.packet.server.play.WindowItemsPacket;
import net.minestom.server.network.packet.server.play.WindowPropertyPacket;
import org.geysermc.mcprotocollib.protocol.codec.MinecraftPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerClosePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetContentPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetDataPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundContainerSetSlotPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundOpenScreenPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundSetCursorItemPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundSetPlayerInventoryPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.entity.player.ClientboundSetHeldSlotPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerButtonClickPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClickPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerClosePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundPlaceRecipePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundRenameItemPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundSetCreativeModeSlotPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundPlayerActionPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundUseItemOnPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundSetCarriedItemPacket;

import net.minestom.server.network.packet.client.play.ClientSetBeaconEffectPacket;
import net.minestom.server.network.packet.client.play.ClientRecipeBookSeenRecipePacket;
import net.minestom.server.network.packet.client.play.ClientSetRecipeBookStatePacket;
import net.minestom.server.network.packet.server.play.DeclareRecipesPacket;
import net.minestom.server.network.packet.server.play.RecipeBookAddPacket;
import net.minestom.server.network.packet.server.play.RecipeBookRemovePacket;
import net.minestom.server.network.packet.server.play.RecipeBookSettingsPacket;
import net.minestom.server.network.packet.server.play.PlaceGhostRecipePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundUpdateRecipesPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundRecipeBookAddPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundRecipeBookRemovePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundRecipeBookSettingsPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.inventory.ClientboundPlaceGhostRecipePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundSetBeaconPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundRecipeBookSeenRecipePacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundRecipeBookChangeSettingsPacket;
import org.geysermc.mcprotocollib.protocol.data.game.recipe.display.RecipeDisplayEntry;

import net.minestom.server.network.packet.client.play.ClientWindowSlotStatePacket;
import net.minestom.server.network.packet.server.play.BlockActionPacket;
import net.minestom.server.network.packet.server.play.WorldEventPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.inventory.ServerboundContainerSlotStateChangedPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundBlockEventPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.level.ClientboundLevelEventPacket;

import java.util.function.Function;
import java.util.OptionalInt;
import java.util.Map;
import net.kyori.adventure.key.Key;
import org.geysermc.mcprotocollib.protocol.data.game.item.component.HolderSet;

/**
 * Lossless wire-format conversion between the pinned Minestom and MCProtocolLib
 * 1.21.7 packet models.
 *
 * Both libraries represent the same vanilla protocol but expose different Java
 * item/component models. Re-encoding through each library's native packet codec
 * preserves data-component patches, state IDs, cursor hashes and changed-slot
 * hashes without maintaining a second item conversion table in ServerMesh.
 */
final class PaperContainerPacketBridge {
    private PaperContainerPacketBridge() {
    }

    static OpenWindowPacket toFrontend(ClientboundOpenScreenPacket packet) {
        return decodeFrontend(packet, OpenWindowPacket.SERIALIZER);
    }

    static WindowItemsPacket toFrontend(ClientboundContainerSetContentPacket packet) {
        return decodeFrontend(packet, WindowItemsPacket.SERIALIZER);
    }

    static SetSlotPacket toFrontend(ClientboundContainerSetSlotPacket packet) {
        return decodeFrontend(packet, SetSlotPacket.SERIALIZER);
    }

    static SetCursorItemPacket toFrontend(ClientboundSetCursorItemPacket packet) {
        return decodeFrontend(packet, SetCursorItemPacket.SERIALIZER);
    }

    static SetPlayerInventorySlotPacket toFrontend(ClientboundSetPlayerInventoryPacket packet) {
        return decodeFrontend(packet, SetPlayerInventorySlotPacket.SERIALIZER);
    }

    static WindowPropertyPacket toFrontend(ClientboundContainerSetDataPacket packet) {
        return decodeFrontend(packet, WindowPropertyPacket.SERIALIZER);
    }

    static CloseWindowPacket toFrontend(ClientboundContainerClosePacket packet) {
        return decodeFrontend(packet, CloseWindowPacket.SERIALIZER);
    }

    static HeldItemChangePacket toFrontend(ClientboundSetHeldSlotPacket packet) {
        int slot = packet.getSlot();
        if (slot < 0 || slot > 8) {
            throw new IllegalArgumentException("invalid Paper held slot " + slot);
        }
        return new HeldItemChangePacket((byte) slot);
    }

    static ServerboundContainerClickPacket toBackend(ClientClickWindowPacket packet) {
        return decodeBackend(packet, ClientClickWindowPacket.SERIALIZER, ServerboundContainerClickPacket::new);
    }

    static ServerboundContainerClosePacket toBackend(ClientCloseWindowPacket packet) {
        return decodeBackend(packet, ClientCloseWindowPacket.SERIALIZER, ServerboundContainerClosePacket::new);
    }

    static ServerboundContainerButtonClickPacket toBackend(ClientClickWindowButtonPacket packet) {
        return decodeBackend(packet, ClientClickWindowButtonPacket.SERIALIZER,
                ServerboundContainerButtonClickPacket::new);
    }

    static ServerboundPlaceRecipePacket toBackend(ClientPlaceRecipePacket packet) {
        // Minestom models the legacy window id as one byte while MCProtocolLib's
        // 1.21.7 packet model writes the current VarInt form, so construct this
        // packet semantically instead of using the otherwise lossless wire bridge.
        return new ServerboundPlaceRecipePacket(
                Byte.toUnsignedInt(packet.windowId()), packet.recipeDisplayId(), packet.makeAll());
    }

    static ServerboundRenameItemPacket toBackend(ClientNameItemPacket packet) {
        return decodeBackend(packet, ClientNameItemPacket.SERIALIZER, ServerboundRenameItemPacket::new);
    }

    static ServerboundSetCreativeModeSlotPacket toBackend(ClientCreativeInventoryActionPacket packet) {
        return decodeBackend(packet, ClientCreativeInventoryActionPacket.SERIALIZER,
                ServerboundSetCreativeModeSlotPacket::new);
    }

    static ServerboundSetCarriedItemPacket toBackend(ClientHeldItemChangePacket packet) {
        return new ServerboundSetCarriedItemPacket(packet.slot());
    }

    static ServerboundUseItemOnPacket toBackend(ClientPlayerBlockPlacementPacket packet) {
        return decodeBackend(packet, ClientPlayerBlockPlacementPacket.SERIALIZER, ServerboundUseItemOnPacket::new);
    }

    static ServerboundPlayerActionPacket toBackend(ClientPlayerDiggingPacket packet) {
        return decodeBackend(packet, ClientPlayerDiggingPacket.SERIALIZER, ServerboundPlayerActionPacket::new);
    }

    static ServerboundContainerSlotStateChangedPacket toBackend(ClientWindowSlotStatePacket packet) {
        return new ServerboundContainerSlotStateChangedPacket(packet.slot(), packet.windowId(), packet.newState());
    }

    static BlockActionPacket toFrontend(ClientboundBlockEventPacket packet) {
        return decodeFrontend(packet, BlockActionPacket.SERIALIZER);
    }

    static WorldEventPacket toFrontend(ClientboundLevelEventPacket packet) {
        return decodeFrontend(packet, WorldEventPacket.SERIALIZER);
    }

    static ServerboundSetBeaconPacket toBackend(ClientSetBeaconEffectPacket packet) {
        return decodeBackend(packet, ClientSetBeaconEffectPacket.SERIALIZER, ServerboundSetBeaconPacket::new);
    }

    static ServerboundRecipeBookSeenRecipePacket toBackend(ClientRecipeBookSeenRecipePacket packet) {
        return new ServerboundRecipeBookSeenRecipePacket(packet.index());
    }

    static ServerboundRecipeBookChangeSettingsPacket toBackend(ClientSetRecipeBookStatePacket packet) {
        return decodeBackend(packet, ClientSetRecipeBookStatePacket.SERIALIZER, ServerboundRecipeBookChangeSettingsPacket::new);
    }

    static DeclareRecipesPacket toFrontend(ClientboundUpdateRecipesPacket packet) {
        return toFrontend(packet, Map.of());
    }

    static DeclareRecipesPacket toFrontend(ClientboundUpdateRecipesPacket packet, Map<Key, int[]> itemTags) {
        var recipes = packet.getStonecutterRecipes().stream().map(recipe ->
                new ClientboundUpdateRecipesPacket.SelectableRecipe(
                        new org.geysermc.mcprotocollib.protocol.data.game.recipe.Ingredient(
                                PaperRecipeIngredients.expand(recipe.input().getValues(), itemTags)),
                        recipe.recipe())).toList();
        return decodeFrontend(new ClientboundUpdateRecipesPacket(packet.getItemSets(), recipes),
                DeclareRecipesPacket.SERIALIZER);
    }

    static RecipeBookAddPacket toFrontend(ClientboundRecipeBookAddPacket packet) {
        return toFrontend(packet, Map.of());
    }

    static RecipeBookAddPacket toFrontend(ClientboundRecipeBookAddPacket packet, Map<Key, int[]> itemTags) {
        // MCProtocolLib 1.21.7-1 reads optional recipe group as wireValue - 1
        // but writes it without adding 1. Correct that only in the temporary
        // codec input, without modifying the original backend packet.
        var entries = packet.getEntries().stream().map(entry -> {
            var c = entry.contents();
            var group = c.group().isPresent() ? OptionalInt.of(c.group().getAsInt() + 1) : OptionalInt.empty();
            // Minestom's pinned Ingredient decoder accepts explicit item IDs only.
            // Expand using this Paper connection's own registry tag snapshot.
            java.util.List<HolderSet> requirements = c.craftingRequirements() == null ? null
                    : c.craftingRequirements().stream()
                        .map(ingredient -> PaperRecipeIngredients.expand(ingredient, itemTags)).toList();
            return new ClientboundRecipeBookAddPacket.Entry(
                    new RecipeDisplayEntry(c.id(), c.display(), group, c.category(), requirements),
                    entry.notification(), entry.highlight());
        }).toList();
        return decodeFrontend(new ClientboundRecipeBookAddPacket(entries, packet.isReplace()), RecipeBookAddPacket.SERIALIZER);
    }

    static RecipeBookRemovePacket toFrontend(ClientboundRecipeBookRemovePacket packet) {
        return decodeFrontend(packet, RecipeBookRemovePacket.SERIALIZER);
    }

    static RecipeBookSettingsPacket toFrontend(ClientboundRecipeBookSettingsPacket packet) {
        return decodeFrontend(packet, RecipeBookSettingsPacket.SERIALIZER);
    }

    static PlaceGhostRecipePacket toFrontend(ClientboundPlaceGhostRecipePacket packet) {
        return decodeFrontend(packet, PlaceGhostRecipePacket.SERIALIZER);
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
                throw new IllegalStateException("Minestom container packet decoder left "
                        + buffer.readableBytes() + " unread bytes for " + packet.getClass().getSimpleName());
            }
            return decoded;
        } finally {
            encoded.release();
        }
    }

    private static <T, R> R decodeBackend(T packet,
                                          NetworkBuffer.Type<T> serializer,
                                          Function<ByteBuf, R> decoder) {
        byte[] bytes = NetworkBuffer.makeArray(serializer, packet, MinecraftServer.process());
        ByteBuf encoded = Unpooled.wrappedBuffer(bytes);
        try {
            R decoded = decoder.apply(encoded);
            if (encoded.isReadable()) {
                throw new IllegalStateException("MCProtocolLib container packet decoder left "
                        + encoded.readableBytes() + " unread bytes for " + packet.getClass().getSimpleName());
            }
            return decoded;
        } finally {
            encoded.release();
        }
    }
}
