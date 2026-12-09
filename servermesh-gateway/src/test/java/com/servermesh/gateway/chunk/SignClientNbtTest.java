package com.servermesh.gateway.chunk;

import com.servermesh.common.blockentity.BlockEntitySnapshot;
import net.kyori.adventure.nbt.BinaryTagTypes;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SignClientNbtTest {
    @Test void modernNativeNbtPreservesFourLinesAndStyle() {
        var snapshot = new BlockEntitySnapshot("west", 1, 150, 2, "minecraft:oak_sign",
                List.of("Utility", "A \"quoted\" label", "Ærø"), "blue", true, null, 0, List.of(), 1);
        var nbt = SignClientNbt.encode(snapshot);
        var front = nbt.getCompound("front_text");
        var lines = front.getList("messages", BinaryTagTypes.STRING);
        assertEquals(4, lines.size());
        assertEquals("Utility", lines.getString(0));
        assertEquals("A \"quoted\" label", lines.getString(1));
        assertEquals("Ærø", lines.getString(2));
        assertEquals("", lines.getString(3));
        assertEquals("blue", front.getString("color"));
        assertEquals(1, front.getByte("has_glowing_text"));
        assertEquals(4, nbt.getCompound("back_text").getList("messages", BinaryTagTypes.STRING).size());
        assertFalse(nbt.keySet().contains("Text1"));
    }
}
