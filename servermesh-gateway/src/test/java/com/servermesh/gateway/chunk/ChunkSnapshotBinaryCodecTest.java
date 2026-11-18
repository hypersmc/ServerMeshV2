package com.servermesh.gateway.chunk;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.blockentity.BlockEntityGuiState;
import com.servermesh.common.blockentity.BlockEntityItemSnapshot;
import com.servermesh.common.blockentity.BlockEntitySnapshot;
import com.servermesh.common.world.BlockLayer;
import com.servermesh.common.world.ChunkBiome;
import com.servermesh.common.world.ChunkBlock;
import com.servermesh.common.world.ChunkSnapshot;
import com.servermesh.common.world.ChunkSnapshotBinaryCodec;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkSnapshotBinaryCodecTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void roundTripsSignedCoordinatesPalettesLayersBiomesAndBlockEntityMetadata() throws Exception {
        int cx = -3, cz = -6;
        BlockEntitySnapshot chest = new BlockEntitySnapshot(
                "overworld-main-west", "minecraft:overworld",
                (cx << 4) + 15, 69, (cz << 4) + 7,
                "minecraft:chest", List.of(), "black", false, "Treasure", 27,
                List.of(new BlockEntityItemSnapshot(2, "minecraft:diamond", 4,
                        "Diamonds", "{custom:1}", "potion=minecraft:water")),
                1700000000000L, 42L, BlockEntityGuiState.EMPTY);
        ChunkSnapshot original = new ChunkSnapshot(
                "overworld-main-west", "minecraft:overworld", cx, cz,
                List.of(new BlockLayer(-64, -61, "minecraft:bedrock")),
                List.of(
                        new ChunkBlock((cx << 4), -64, (cz << 4), "minecraft:bedrock"),
                        new ChunkBlock((cx << 4) + 15, 69, (cz << 4) + 7, "minecraft:chest[facing=north,type=single,waterlogged=false]"),
                        new ChunkBlock((cx << 4) + 3, 319, (cz << 4) + 10, "minecraft:oak_leaves[persistent=false,distance=3,waterlogged=false]")),
                List.of(chest),
                List.of(new ChunkBiome((cx << 4) + 2, -62, (cz << 4) + 2, "minecraft:deep_dark"),
                        new ChunkBiome((cx << 4) + 14, 74, (cz << 4) + 14, "minecraft:forest")));

        byte[] encoded = ChunkSnapshotBinaryCodec.encode(original, MAPPER);
        ChunkSnapshot decoded = ChunkSnapshotBinaryCodec.decode(encoded, MAPPER);
        assertEquals(original, decoded);
    }

    @Test
    void compressesRepeatedFullChunkContentMoreThanJson() throws Exception {
        int cx = 15, cz = -9;
        List<ChunkBlock> blocks = new ArrayList<>();
        for (int y = -64; y < 0; y += 4) {
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    blocks.add(new ChunkBlock((cx << 4) + x, y, (cz << 4) + z,
                            "minecraft:deepslate"));
                }
            }
        }
        ChunkSnapshot snapshot = new ChunkSnapshot(
                "overworld-main-east", "minecraft:overworld", cx, cz,
                List.of(), blocks, List.of(), List.of());
        byte[] binary = ChunkSnapshotBinaryCodec.encode(snapshot, MAPPER);
        byte[] json = MAPPER.writeValueAsBytes(snapshot);
        assertTrue(binary.length < json.length / 3,
                "paletted compressed form should be well below JSON for repeated terrain: "
                        + binary.length + " vs " + json.length);
        assertEquals(snapshot, ChunkSnapshotBinaryCodec.decode(binary, MAPPER));
    }

    @Test
    void rejectsWrongWireVersionAndCorruptPayload() throws Exception {
        ChunkSnapshot snapshot = new ChunkSnapshot("west", 0, 0, List.of());
        byte[] valid = ChunkSnapshotBinaryCodec.encode(snapshot, MAPPER);
        byte[] badVersion = valid.clone();
        badVersion[4] = 42;
        assertThrows(IOException.class, () -> ChunkSnapshotBinaryCodec.decode(badVersion, MAPPER));
        byte[] badMagic = valid.clone();
        badMagic[0] = 0;
        assertThrows(IOException.class, () -> ChunkSnapshotBinaryCodec.decode(badMagic, MAPPER));
        assertThrows(IOException.class, () -> ChunkSnapshotBinaryCodec.decode(
                java.util.Arrays.copyOf(valid, valid.length - 3), MAPPER));
    }

    @Test
    void rejectsOutOfChunkCoordinatesBeforeEncoding() {
        ChunkSnapshot snapshot = new ChunkSnapshot("west", "minecraft:overworld", 2, 0,
                List.of(), List.of(new ChunkBlock(0, 64, 0, "minecraft:stone")),
                List.of(), List.of());
        assertThrows(IOException.class, () -> ChunkSnapshotBinaryCodec.encode(snapshot, MAPPER));
    }
}
