package com.servermesh.gateway.chunk;

import com.servermesh.common.blockentity.BlockEntitySnapshot;
import com.servermesh.common.world.BlockLayer;
import com.servermesh.common.world.ChunkBiome;
import com.servermesh.common.world.ChunkBlock;
import com.servermesh.common.world.ChunkSnapshot;

import net.kyori.adventure.key.Key;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.LightingChunk;
import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.block.BlockHandler;
import net.minestom.server.instance.generator.GenerationUnit;
import net.minestom.server.tag.Tag;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ChunkSnapshotApplier {
    private static final SignBlockHandler SIGN_HANDLER = new SignBlockHandler();
    private static final Tag<String> SIGN_COLOR = Tag.String("Color");
    private static final Tag<Boolean> SIGN_GLOWING_TEXT = Tag.Boolean("GlowingText");
    private static final Tag<String> SIGN_TEXT_1 = Tag.String("Text1");
    private static final Tag<String> SIGN_TEXT_2 = Tag.String("Text2");
    private static final Tag<String> SIGN_TEXT_3 = Tag.String("Text3");
    private static final Tag<String> SIGN_TEXT_4 = Tag.String("Text4");
    private static final Collection<Tag<?>> SIGN_BLOCK_ENTITY_TAGS = List.of(
            SIGN_COLOR,
            SIGN_GLOWING_TEXT,
            SIGN_TEXT_1,
            SIGN_TEXT_2,
            SIGN_TEXT_3,
            SIGN_TEXT_4
    );

    private ChunkSnapshotApplier() {
    }

    public static void applyToGeneration(GenerationUnit unit, ChunkSnapshot snapshot) {
        Map<Long, BlockEntitySnapshot> blockEntities = blockEntitiesByPosition(snapshot);
        for (BlockLayer layer : snapshot.layers()) {
            unit.modifier().fillHeight(layer.fromY(), layer.toY(), block(layer.block()));
        }
        for (ChunkBlock patch : snapshot.blocks()) {
            BlockEntitySnapshot blockEntity = blockEntities.get(positionKey(patch.blockX(), patch.y(), patch.blockZ()));
            unit.modifier().setBlock(patch.blockX(), patch.y(), patch.blockZ(), block(patch.block(), blockEntity));
        }
        applyBiomesReflectively(unit.modifier(), snapshot.biomes());
    }

    public static void rewriteChunkAsEmpty(Chunk chunk) {
        withFrozenLightingInvalidation(chunk, () -> {
            chunk.reset();
            chunk.invalidate();
        });
    }

    public static void rewriteChunkFromSnapshot(Chunk chunk, ChunkSnapshot snapshot) {
        Map<Long, BlockEntitySnapshot> blockEntities = blockEntitiesByPosition(snapshot);
        withFrozenLightingInvalidation(chunk, () -> {
            chunk.reset();
            for (BlockLayer layer : snapshot.layers()) {
                Block block = block(layer.block());
                int fromY = Math.max(layer.fromY(), chunk.getMinSection() * Chunk.CHUNK_SECTION_SIZE);
                int toY = Math.min(layer.toY(), chunk.getMaxSection() * Chunk.CHUNK_SECTION_SIZE);
                for (int y = fromY; y < toY; y++) {
                    for (int x = 0; x < Chunk.CHUNK_SIZE_X; x++) {
                        for (int z = 0; z < Chunk.CHUNK_SIZE_Z; z++) {
                            chunk.setBlock(x, y, z, block);
                        }
                    }
                }
            }
            for (ChunkBlock patch : snapshot.blocks()) {
                int localX = Math.floorMod(patch.blockX(), Chunk.CHUNK_SIZE_X);
                int localZ = Math.floorMod(patch.blockZ(), Chunk.CHUNK_SIZE_Z);
                BlockEntitySnapshot blockEntity = blockEntities.get(positionKey(patch.blockX(), patch.y(), patch.blockZ()));
                chunk.setBlock(localX, patch.y(), localZ, block(patch.block(), blockEntity));
            }
            applyBiomesReflectively(chunk, localBiomesForChunk(chunk, snapshot.biomes()));
            chunk.invalidate();
        });
    }



    private static List<ChunkBiome> localBiomesForChunk(Chunk chunk, List<ChunkBiome> biomes) {
        if (chunk == null || biomes == null || biomes.isEmpty()) {
            return List.of();
        }
        int baseX = chunk.getChunkX() * Chunk.CHUNK_SIZE_X;
        int baseZ = chunk.getChunkZ() * Chunk.CHUNK_SIZE_Z;
        List<ChunkBiome> local = new java.util.ArrayList<>(biomes.size());
        for (ChunkBiome biome : biomes) {
            local.add(new ChunkBiome(Math.floorMod(biome.blockX() - baseX, Chunk.CHUNK_SIZE_X), biome.y(),
                    Math.floorMod(biome.blockZ() - baseZ, Chunk.CHUNK_SIZE_Z), biome.biome()));
        }
        return local;
    }

    /**
     * Apply Paper biome samples when the local Minestom version exposes a compatible
     * setBiome API. The Minestom biome API has changed across versions, so this is
     * intentionally reflective and fail-soft: chunks still stream blocks if biome
     * application is unavailable, while versions with RegistryKey/NamespaceID based
     * biome setters get proper Nether/End biome colour/fog data.
     */
    private static void applyBiomesReflectively(Object target, List<ChunkBiome> biomes) {
        if (target == null || biomes == null || biomes.isEmpty()) {
            return;
        }
        java.lang.reflect.Method method = findBiomeSetter(target.getClass());
        if (method == null) {
            return;
        }
        Class<?> biomeType = method.getParameterTypes()[3];
        java.util.Map<String, Object> biomeCache = new java.util.HashMap<>();
        for (ChunkBiome biome : biomes) {
            Object biomeValue = biomeCache.computeIfAbsent(biome.biome(), key -> createBiomeValue(biomeType, key));
            if (biomeValue == null) {
                return;
            }
            try {
                method.invoke(target, biome.blockX(), biome.y(), biome.blockZ(), biomeValue);
            } catch (Throwable ignored) {
                return;
            }
        }
    }

    private static java.lang.reflect.Method findBiomeSetter(Class<?> type) {
        Class<?> current = type;
        while (current != null) {
            for (java.lang.reflect.Method method : current.getMethods()) {
                if (!"setBiome".equals(method.getName())) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 4
                        && params[0] == int.class
                        && params[1] == int.class
                        && params[2] == int.class) {
                    method.setAccessible(true);
                    return method;
                }
            }
            current = current.getSuperclass();
        }
        return null;
    }

    private static Object createBiomeValue(Class<?> biomeType, String biomeKey) {
        if (biomeType == null || biomeKey == null || biomeKey.isBlank()) {
            return null;
        }
        if (biomeType == String.class) {
            return biomeKey;
        }
        Object directKey = createRegistryKeyValue(biomeType, biomeKey);
        if (directKey != null) {
            return directKey;
        }
        // Some APIs expect a NamespaceID/key object directly. Try common factories on the
        // requested type before giving up.
        return createNamespaceValue(biomeType, biomeKey);
    }

    private static Object createRegistryKeyValue(Class<?> registryKeyType, String key) {
        String[] names = { "of", "key", "unsafeOf", "from", "fromKey", "fromNamespaceId" };
        for (String name : names) {
            Object value = invokeStaticFactory(registryKeyType, name, key);
            if (value != null) {
                return value;
            }
            Object namespace = createNamespaceValueForName(key);
            if (namespace != null) {
                value = invokeStaticFactory(registryKeyType, name, namespace);
                if (value != null) {
                    return value;
                }
            }
        }
        // Common enum/constant style fallback for APIs that expose Biome.PLAINS, etc.
        try {
            String fieldName = key.substring(key.indexOf(':') + 1).toUpperCase(java.util.Locale.ROOT);
            return registryKeyType.getField(fieldName).get(null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object createNamespaceValueForName(String key) {
        String[] classNames = {
                "net.minestom.server.utils.NamespaceID",
                "net.minestom.server.utils.NamespaceId",
                "net.kyori.adventure.key.Key"
        };
        for (String className : classNames) {
            try {
                Object value = createNamespaceValue(Class.forName(className), key);
                if (value != null) {
                    return value;
                }
            } catch (Throwable ignored) {
                // Try next known key class.
            }
        }
        return null;
    }

    private static Object createNamespaceValue(Class<?> namespaceType, String key) {
        String[] names = { "from", "fromKey", "of", "key", "namespace", "minecraft" };
        for (String name : names) {
            Object value = invokeStaticFactory(namespaceType, name, key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static Object invokeStaticFactory(Class<?> type, String methodName, Object arg) {
        try {
            for (java.lang.reflect.Method method : type.getMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(method.getModifiers()) || !method.getName().equals(methodName)) {
                    continue;
                }
                Class<?>[] params = method.getParameterTypes();
                if (params.length != 1) {
                    continue;
                }
                if (arg instanceof String && params[0] == String.class) {
                    Object value = method.invoke(null, arg);
                    if (value != null && type.isInstance(value)) {
                        return value;
                    }
                } else if (!(arg instanceof String) && params[0].isInstance(arg)) {
                    Object value = method.invoke(null, arg);
                    if (value != null && type.isInstance(value)) {
                        return value;
                    }
                }
            }
        } catch (Throwable ignored) {
            return null;
        }
        return null;
    }

    public static Block block(String key, BlockEntitySnapshot blockEntity) {
        Block block = block(key);
        if (blockEntity == null || !blockEntity.hasSignTextData()) {
            return block;
        }
        return withSignText(block, blockEntity);
    }

    public static Block block(String key) {
        if (key == null || key.isBlank()) {
            return Block.AIR;
        }
        String state = key.trim();
        try {
            // Paper now sends full Bukkit block-data strings for snapshots and live deltas. Minestom
            // can parse vanilla-style state strings directly, which preserves stairs, slabs, doors,
            // trapdoors, leaves, waterlogged states, redstone power, etc. This is much safer than
            // manually stripping the material and re-applying a hand-built property map.
            Block parsed = Block.fromState(state);
            if (parsed != null) {
                return parsed;
            }
        } catch (Exception ignored) {
            // Fall through to the compatibility parser below. Some old demo nodes still send plain
            // material keys and some experimental adapters may send partial state strings.
        }
        try {
            int stateStart = state.indexOf('[');
            if (stateStart > 0 && state.endsWith("]")) {
                String baseKey = state.substring(0, stateStart);
                Block base = Block.fromKey(baseKey);
                if (base == null) {
                    return Block.AIR;
                }
                Map<String, String> properties = parseProperties(state.substring(stateStart + 1, state.length() - 1));
                if (properties.isEmpty()) {
                    return base;
                }
                try {
                    return base.withProperties(properties);
                } catch (Exception invalidProperties) {
                    // Do not turn unknown/partially incompatible stateful blocks into stone. Keeping
                    // the base block is a much better failure mode for player-facing snapshots.
                    return base;
                }
            }
            Block block = Block.fromKey(state);
            return block == null ? Block.AIR : block;
        } catch (Exception ignored) {
            return Block.AIR;
        }
    }

    private static Block withSignText(Block block, BlockEntitySnapshot snapshot) {
        List<String> lines = snapshot.signLines();
        return block
                .withHandler(SIGN_HANDLER)
                .withTag(SIGN_COLOR, snapshot.textColor())
                .withTag(SIGN_GLOWING_TEXT, snapshot.glowingText())
                .withTag(SIGN_TEXT_1, signJson(lines, 0))
                .withTag(SIGN_TEXT_2, signJson(lines, 1))
                .withTag(SIGN_TEXT_3, signJson(lines, 2))
                .withTag(SIGN_TEXT_4, signJson(lines, 3));
    }

    private static String signJson(List<String> lines, int index) {
        String text = index < lines.size() && lines.get(index) != null ? lines.get(index) : "";
        return "{\"text\":\"" + jsonEscape(text) + "\"}";
    }

    private static String jsonEscape(String value) {
        StringBuilder builder = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> builder.append("\\\\");
                case '"' -> builder.append("\\\"");
                case '\n' -> builder.append("\\n");
                case '\r' -> builder.append("\\r");
                case '\t' -> builder.append("\\t");
                default -> {
                    if (c < 0x20) {
                        builder.append(String.format("\\u%04x", (int) c));
                    } else {
                        builder.append(c);
                    }
                }
            }
        }
        return builder.toString();
    }

    private static Map<Long, BlockEntitySnapshot> blockEntitiesByPosition(ChunkSnapshot snapshot) {
        Map<Long, BlockEntitySnapshot> map = new LinkedHashMap<>();
        for (BlockEntitySnapshot blockEntity : snapshot.blockEntities()) {
            map.put(positionKey(blockEntity.blockX(), blockEntity.blockY(), blockEntity.blockZ()), blockEntity);
        }
        return map;
    }

    private static long positionKey(int x, int y, int z) {
        long key = ((long) x & 0x3FFFFFFL) << 38;
        key |= ((long) z & 0x3FFFFFFL) << 12;
        key |= (long) y & 0xFFFL;
        return key;
    }

    private static Map<String, String> parseProperties(String raw) {
        Map<String, String> properties = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return properties;
        }
        for (String part : raw.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0 || eq >= part.length() - 1) {
                continue;
            }
            String key = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if (!key.isEmpty() && !value.isEmpty()) {
                properties.put(key, value);
            }
        }
        return properties;
    }

    private static void withFrozenLightingInvalidation(Chunk chunk, Runnable task) {
        if (chunk instanceof LightingChunk lightingChunk) {
            lightingChunk.setFreezeInvalidation(true);
            try {
                task.run();
            } finally {
                lightingChunk.setFreezeInvalidation(false);
                lightingChunk.invalidate();
                lightingChunk.invalidateResendDelay();
            }
            return;
        }
        task.run();
    }

    private static final class SignBlockHandler implements BlockHandler {
        @Override
        public Collection<Tag<?>> getBlockEntityTags() {
            return SIGN_BLOCK_ENTITY_TAGS;
        }

        @Override
        public byte getBlockEntityAction() {
            return 9;
        }

        @Override
        public Key getKey() {
            return Key.key("minecraft", "sign");
        }
    }
}