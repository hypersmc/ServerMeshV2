package com.servermesh.gateway.chunk;

import com.servermesh.common.blockentity.BlockEntitySnapshot;
import net.kyori.adventure.nbt.BinaryTagTypes;
import net.kyori.adventure.nbt.CompoundBinaryTag;
import net.kyori.adventure.nbt.ListBinaryTag;
import net.kyori.adventure.nbt.StringBinaryTag;
import java.util.List;

/** Minecraft 1.21.5+ sign components are native NBT, not legacy JSON strings. */
final class SignClientNbt {
    private SignClientNbt() {}

    static CompoundBinaryTag encode(BlockEntitySnapshot snapshot) {
        return CompoundBinaryTag.builder()
                .put("front_text", side(snapshot.signLines(), snapshot.textColor(), snapshot.glowingText()))
                .put("back_text", side(List.of(), "black", false))
                .putByte("is_waxed", (byte) 0)
                .build();
    }

    private static CompoundBinaryTag side(List<String> lines, String color, boolean glow) {
        var messages = ListBinaryTag.builder(BinaryTagTypes.STRING);
        for (int i = 0; i < 4; i++) {
            messages.add(StringBinaryTag.stringBinaryTag(i < lines.size() ? lines.get(i) : ""));
        }
        return CompoundBinaryTag.builder()
                .put("messages", messages.build())
                .putString("color", color)
                .putByte("has_glowing_text", (byte) (glow ? 1 : 0))
                .build();
    }
}
