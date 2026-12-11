package com.servermesh.common.world;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.common.blockentity.BlockEntitySnapshot;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * ServerMesh's first versioned binary wire format for full semantic chunk snapshots.
 *
 * Frame: magic(4), version(1), compression(1), DEFLATE(BEST_SPEED, nowrap=true)
 * payload, raw-data CRC32(4). The payload uses per-chunk block-state and biome palettes, local x/z
 * positions, zigzag-encoded signed y coordinates, and varint palette indices.
 * Existing block-entity JSON is preserved for a lossless compatibility bridge.
 *
 * Only call encode() on a background HTTP/transport worker: chunk/block capture
 * belongs to Paper's server thread, but compression and serialization do not.
 */
public final class ChunkSnapshotBinaryCodec {
    public static final String CONTENT_TYPE = "application/vnd.servermesh.chunk-v1";
    private static final int MAGIC = 0x534D4348; // SMCH
    private static final int VERSION = 1;
    private static final int COMPRESSION_DEFLATE = 1;
    public static final int MAX_WIRE_BYTES = 24 * 1024 * 1024;
    private static final int MAX_DECODED_BYTES = 32 * 1024 * 1024;
    private static final int MAX_STRING_BYTES = 8192;
    private static final int MAX_PALETTE = 16384;
    private static final int MAX_LAYERS = 4096;
    private static final int MAX_BLOCKS = 262144;
    private static final int MAX_BIOMES = 32768;
    private static final int MAX_BLOCK_ENTITIES = 8192;
    private static final int MAX_ENTITY_JSON_BYTES = 16 * 1024 * 1024;
    private static final TypeReference<List<BlockEntitySnapshot>> ENTITIES_TYPE = new TypeReference<>() {};

    private ChunkSnapshotBinaryCodec() {}

    public static byte[] encode(ChunkSnapshot snapshot, ObjectMapper mapper) throws IOException {
        if (snapshot == null || mapper == null) throw new IllegalArgumentException("snapshot/mapper missing");
        if (snapshot.layers().size() > MAX_LAYERS || snapshot.blocks().size() > MAX_BLOCKS
                || snapshot.biomes().size() > MAX_BIOMES || snapshot.blockEntities().size() > MAX_BLOCK_ENTITIES) {
            throw new IOException("chunk snapshot exceeds binary v1 element limits");
        }

        Map<String, Integer> blockPalette = new LinkedHashMap<>();
        for (BlockLayer layer : snapshot.layers()) addPalette(blockPalette, layer.block());
        for (ChunkBlock block : snapshot.blocks()) addPalette(blockPalette, block.block());
        Map<String, Integer> biomePalette = new LinkedHashMap<>();
        for (ChunkBiome biome : snapshot.biomes()) addPalette(biomePalette, biome.biome());

        ByteArrayOutputStream bytes = new ByteArrayOutputStream(32768);
        DataOutputStream header = new DataOutputStream(bytes);
        header.writeInt(MAGIC);
        header.writeByte(VERSION);
        header.writeByte(COMPRESSION_DEFLATE);
        Deflater compressor = new Deflater(Deflater.BEST_SPEED, true);
        CRC32 checksum = new CRC32();
        try {
            try (DataOutputStream out = new DataOutputStream(
                    new CheckedOutputStream(new DeflaterOutputStream(bytes, compressor, 8192), checksum))) {
                writeString(out, snapshot.shardId());
                writeString(out, snapshot.dimension());
                out.writeInt(snapshot.chunkX());
                out.writeInt(snapshot.chunkZ());

                writePalette(out, blockPalette);
                writeCount(out, snapshot.layers().size(), MAX_LAYERS);
                for (BlockLayer layer : snapshot.layers()) {
                    writeSigned(out, layer.fromY());
                    writeSigned(out, layer.toY());
                    writeVarint(out, blockPalette.get(layer.block()));
                }

                writeCount(out, snapshot.blocks().size(), MAX_BLOCKS);
                for (ChunkBlock block : snapshot.blocks()) {
                    out.writeByte(localPosition(block.blockX(), block.blockZ(), snapshot.chunkX(), snapshot.chunkZ()));
                    writeSigned(out, block.y());
                    writeVarint(out, blockPalette.get(block.block()));
                }

                writePalette(out, biomePalette);
                writeCount(out, snapshot.biomes().size(), MAX_BIOMES);
                for (ChunkBiome biome : snapshot.biomes()) {
                    out.writeByte(localPosition(biome.blockX(), biome.blockZ(), snapshot.chunkX(), snapshot.chunkZ()));
                    writeSigned(out, biome.y());
                    writeVarint(out, biomePalette.get(biome.biome()));
                }

                writeCount(out, snapshot.blockEntities().size(), MAX_BLOCK_ENTITIES);
                if (!snapshot.blockEntities().isEmpty()) {
                    byte[] entities = mapper.writeValueAsBytes(snapshot.blockEntities());
                    if (entities.length > MAX_ENTITY_JSON_BYTES) {
                        throw new IOException("block entity payload exceeds binary v1 limit");
                    }
                    writeVarint(out, entities.length);
                    out.write(entities);
                }
            }
        } finally {
            compressor.end();
        }
        header.writeInt((int) checksum.getValue());
        if (bytes.size() > MAX_WIRE_BYTES) throw new IOException("chunk snapshot exceeds binary wire size limit");
        return bytes.toByteArray();
    }

    public static ChunkSnapshot decode(byte[] bytes, ObjectMapper mapper) throws IOException {
        if (mapper == null || bytes == null || bytes.length < 11 || bytes.length > MAX_WIRE_BYTES) {
            throw new IOException("invalid binary chunk frame size");
        }
        DataInputStream header = new DataInputStream(new ByteArrayInputStream(bytes));
        if (header.readInt() != MAGIC) throw new IOException("bad binary chunk magic");
        int version = header.readUnsignedByte();
        int compression = header.readUnsignedByte();
        if (version != VERSION || compression != COMPRESSION_DEFLATE) {
            throw new IOException("unsupported binary chunk version/compression " + version + "/" + compression);
        }

        int checksumOffset = bytes.length - 4;
        int expectedChecksum = java.nio.ByteBuffer.wrap(bytes, checksumOffset, 4).getInt();
        CheckedInputStream checked = new CheckedInputStream(
                new BoundedInputStream(new InflaterInputStream(
                        new ByteArrayInputStream(bytes, 6, bytes.length - 10),
                        new Inflater(true)), MAX_DECODED_BYTES), new CRC32());
        try (DataInputStream in = new DataInputStream(checked)) {
            String shardId = readString(in);
            String dimension = readString(in);
            int chunkX = in.readInt();
            int chunkZ = in.readInt();

            List<String> blockPalette = readPalette(in);
            int layerCount = readCount(in, MAX_LAYERS);
            List<BlockLayer> layers = new ArrayList<>(layerCount);
            for (int i = 0; i < layerCount; i++) {
                int fromY = readSigned(in), toY = readSigned(in);
                layers.add(new BlockLayer(fromY, toY, paletteValue(blockPalette, readVarint(in))));
            }

            int blockCount = readCount(in, MAX_BLOCKS);
            List<ChunkBlock> blocks = new ArrayList<>(blockCount);
            for (int i = 0; i < blockCount; i++) {
                int xz = in.readUnsignedByte();
                int y = readSigned(in);
                String block = paletteValue(blockPalette, readVarint(in));
                blocks.add(new ChunkBlock((chunkX << 4) | ((xz >>> 4) & 15),
                        y, (chunkZ << 4) | (xz & 15), block));
            }

            List<String> biomePalette = readPalette(in);
            int biomeCount = readCount(in, MAX_BIOMES);
            List<ChunkBiome> biomes = new ArrayList<>(biomeCount);
            for (int i = 0; i < biomeCount; i++) {
                int xz = in.readUnsignedByte();
                int y = readSigned(in);
                biomes.add(new ChunkBiome((chunkX << 4) | ((xz >>> 4) & 15),
                        y, (chunkZ << 4) | (xz & 15), paletteValue(biomePalette, readVarint(in))));
            }

            int entityCount = readCount(in, MAX_BLOCK_ENTITIES);
            List<BlockEntitySnapshot> entities = List.of();
            if (entityCount > 0) {
                int len = readCount(in, MAX_ENTITY_JSON_BYTES);
                byte[] json = new byte[len];
                in.readFully(json);
                // Paper's JSON serializer also includes derived isFoo() GUI
                // getters. Those are not record constructor fields, so the
                // payload reader must tolerate them (as the gateway's legacy
                // mapper already does) without relaxing the binary frame checks.
                entities = mapper.readerFor(ENTITIES_TYPE)
                        .without(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                        .readValue(json);
                if (entities == null || entities.size() != entityCount) {
                    throw new IOException("block entity count mismatch");
                }
            }
            if (in.read() != -1) throw new IOException("unexpected trailing binary chunk payload");
            if ((int) checked.getChecksum().getValue() != expectedChecksum) {
                throw new IOException("binary chunk CRC mismatch");
            }
            return new ChunkSnapshot(shardId, dimension, chunkX, chunkZ, layers, blocks, entities, biomes);
        } catch (RuntimeException e) {
            throw new IOException("invalid binary chunk payload", e);
        }
    }

    private static int localPosition(int blockX, int blockZ, int chunkX, int chunkZ) throws IOException {
        if (Math.floorDiv(blockX, 16) != chunkX || Math.floorDiv(blockZ, 16) != chunkZ) {
            throw new IOException("block/biome sample outside snapshot chunk");
        }
        return (Math.floorMod(blockX, 16) << 4) | Math.floorMod(blockZ, 16);
    }

    private static void addPalette(Map<String, Integer> palette, String key) throws IOException {
        if (key == null || key.isEmpty()) throw new IOException("missing palette key");
        if (!palette.containsKey(key)) {
            if (palette.size() >= MAX_PALETTE) throw new IOException("chunk palette exceeds limit");
            palette.put(key, palette.size());
        }
    }

    private static void writePalette(DataOutputStream out, Map<String, Integer> palette) throws IOException {
        writeCount(out, palette.size(), MAX_PALETTE);
        for (String value : palette.keySet()) writeString(out, value);
    }

    private static List<String> readPalette(DataInputStream in) throws IOException {
        int count = readCount(in, MAX_PALETTE);
        List<String> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) values.add(readString(in));
        return values;
    }

    private static String paletteValue(List<String> palette, int index) throws IOException {
        if (index < 0 || index >= palette.size()) throw new IOException("invalid palette index");
        return palette.get(index);
    }

    private static void writeString(DataOutputStream out, String value) throws IOException {
        if (value == null) throw new IOException("null string in binary snapshot");
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_STRING_BYTES) throw new IOException("string exceeds binary chunk limit");
        writeVarint(out, bytes.length);
        out.write(bytes);
    }

    private static String readString(DataInputStream in) throws IOException {
        int length = readCount(in, MAX_STRING_BYTES);
        byte[] bytes = new byte[length];
        in.readFully(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void writeCount(DataOutputStream out, int count, int maximum) throws IOException {
        if (count < 0 || count > maximum) throw new IOException("binary chunk count outside allowed range");
        writeVarint(out, count);
    }

    private static int readCount(DataInputStream in, int maximum) throws IOException {
        int value = readVarint(in);
        if (value < 0 || value > maximum) throw new IOException("binary chunk count outside allowed range");
        return value;
    }

    private static void writeSigned(DataOutputStream out, int value) throws IOException {
        writeVarint(out, (value << 1) ^ (value >> 31));
    }

    private static int readSigned(DataInputStream in) throws IOException {
        int value = readVarint(in);
        return (value >>> 1) ^ -(value & 1);
    }

    private static void writeVarint(DataOutputStream out, int value) throws IOException {
        while ((value & ~127) != 0) {
            out.writeByte((value & 127) | 128);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    private static int readVarint(DataInputStream in) throws IOException {
        int result = 0;
        for (int i = 0; i < 5; i++) {
            int value = in.readUnsignedByte();
            if (i == 4 && (value & 0xF0) != 0) {
                throw new IOException("binary chunk varint overflow");
            }
            result |= (value & 0x7F) << (i * 7);
            if ((value & 0x80) == 0) return result;
        }
        throw new IOException("binary chunk varint exceeds five bytes");
    }

    private static final class BoundedInputStream extends FilterInputStream {
        private final long maximum;
        private long used;

        BoundedInputStream(InputStream in, long maximum) {
            super(in);
            this.maximum = maximum;
        }

        @Override
        public int read() throws IOException {
            int value = super.read();
            if (value != -1 && ++used > maximum) throw new IOException("binary chunk exceeds decoded size limit");
            return value;
        }

        @Override
        public int read(byte[] bytes, int off, int len) throws IOException {
            int read = in.read(bytes, off, len);
            if (read > 0 && (used += read) > maximum) throw new IOException("binary chunk exceeds decoded size limit");
            return read;
        }
    }
}
