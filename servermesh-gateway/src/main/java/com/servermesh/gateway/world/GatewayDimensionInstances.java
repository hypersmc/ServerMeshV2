package com.servermesh.gateway.world;

import com.servermesh.common.world.MeshDimension;
import com.servermesh.gateway.block.BlockEntityStore;
import com.servermesh.gateway.chunk.MeshChunkGenerator;
import com.servermesh.gateway.chunk.ChunkStreamDiagnostics;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.gateway.lifecycle.ShardHealthMonitor;
import com.servermesh.gateway.player.PlayerDimensionManager;
import com.servermesh.gateway.routing.RegionDirectory;
import com.servermesh.nodeapi.MeshNodeClient;

import net.minestom.server.ServerFlag;
import net.minestom.server.coordinate.Pos;
import net.minestom.server.entity.Player;
import net.minestom.server.instance.Instance;
import net.minestom.server.instance.InstanceContainer;
import net.minestom.server.instance.Chunk;
import net.minestom.server.instance.IChunkLoader;
import net.minestom.server.instance.InstanceManager;
import net.minestom.server.instance.LightingChunk;
import net.minestom.server.network.ConnectionState;
import net.minestom.server.network.packet.server.CachedPacket;
import net.minestom.server.network.packet.server.SendablePacket;
import net.minestom.server.registry.RegistryKey;
import net.minestom.server.world.DimensionType;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Owns the client-facing Minestom instances used for mesh dimensions.
 *
 * ServerMesh routes real world authority by mesh dimension + position. Keeping one
 * Minestom instance per mesh dimension prevents Nether/End chunks at the same x/z
 * from overwriting or reusing overworld chunks in the client-facing gateway layer.
 */
public final class GatewayDimensionInstances {
    private final GatewayConfig config;
    private final InstanceManager instanceManager;
    private final Map<String, InstanceContainer> instances = new ConcurrentHashMap<>();
    private final Map<String, InstanceContainer> holdInstances = new ConcurrentHashMap<>();

    public GatewayDimensionInstances(GatewayConfig config, InstanceManager instanceManager) {
        this.config = Objects.requireNonNull(config, "config");
        this.instanceManager = instanceManager;
    }

    public static GatewayDimensionInstances create(GatewayConfig config, InstanceManager instanceManager, RegionDirectory directory) {
        GatewayDimensionInstances result = new GatewayDimensionInstances(config, instanceManager);
        result.ensureDimension(config.defaultDimension);
        result.ensureDimension(config.spawnDimension);
        result.holdInstance(config.defaultDimension);
        result.holdInstance(config.spawnDimension);
        if (directory != null) {
            for (String dimension : result.configuredDimensions(directory)) {
                result.ensureDimension(dimension);
                result.holdInstance(dimension);
            }
        }
        return result;
    }

    public static GatewayDimensionInstances single(InstanceContainer instance, GatewayConfig config) {
        GatewayDimensionInstances result = new GatewayDimensionInstances(config == null ? new GatewayConfig() : config, null);
        InstanceContainer nonNull = Objects.requireNonNull(instance, "instance");
        result.instances.put(MeshDimension.normalize(result.config.defaultDimension), nonNull);
        result.instances.put(MeshDimension.OVERWORLD, nonNull);
        return result;
    }

    public void installGenerators(RegionDirectory directory,
                                  MeshNodeClient shardClient,
                                  ShardHealthMonitor healthMonitor,
                                  BlockEntityStore blockEntityStore) {
        installGenerators(directory, shardClient, healthMonitor, blockEntityStore, null);
    }

    public void installGenerators(RegionDirectory directory,
                                  MeshNodeClient shardClient,
                                  ShardHealthMonitor healthMonitor,
                                  BlockEntityStore blockEntityStore,
                                  ChunkStreamDiagnostics diagnostics) {
        for (Map.Entry<String, InstanceContainer> entry : instances.entrySet()) {
            entry.getValue().setGenerator(new MeshChunkGenerator(directory, shardClient,
                    healthMonitor, blockEntityStore, entry.getKey(), diagnostics));
        }
    }

    public InstanceContainer defaultInstance() {
        return instance(config.defaultDimension);
    }

    public InstanceContainer spawnInstance() {
        return instance(config.spawnDimension);
    }

    public InstanceContainer instanceFor(Player player, PlayerDimensionManager playerDimensions) {
        if (player == null) {
            return defaultInstance();
        }
        String dimension = playerDimensions == null ? config.defaultDimension : playerDimensions.dimension(player);
        return instance(dimension);
    }

    public InstanceContainer instance(String dimension) {
        return ensureDimension(dimension);
    }

    /**
     * Returns a gateway-only instance used while Paper authority is unavailable.
     * It uses the same client dimension type as the requested mesh dimension but has a local,
     * always-available floor generator and is never connected to shard world state.
     */
    public InstanceContainer holdInstance(String dimension) {
        String normalized = MeshDimension.normalize(dimension);
        return holdInstances.computeIfAbsent(normalized, this::createHoldInstance);
    }

    /**
     * Revalidates the complete first-spawn chunk window immediately before Minestom receives the
     * holding instance in {@code AsyncPlayerConfigurationEvent}. The hold world is intentionally
     * memory-only and immutable, so this is normally just a cheap loaded/cache check. If a chunk
     * was unexpectedly unloaded, it is regenerated, the affected area is relit, and all full chunk
     * packets are serialized into Minestom's packet cache before the configuration listener returns.
     */
    public HoldSpawnReadiness prepareHoldSpawn(String dimension, Pos spawnPosition) {
        String normalized = MeshDimension.normalize(dimension);
        InstanceContainer instance = holdInstance(normalized);
        Pos nonNullPosition = Objects.requireNonNull(spawnPosition, "spawnPosition");
        return prepareHoldSpawn(instance, normalized, nonNullPosition, false);
    }


    public Set<String> dimensions() {
        return Set.copyOf(instances.keySet());
    }

    private Set<String> configuredDimensions(RegionDirectory directory) {
        Set<String> result = new LinkedHashSet<>();
        directory.shards().forEach(route -> result.add(route.dimension()));
        return result;
    }

    private InstanceContainer ensureDimension(String dimension) {
        String normalized = MeshDimension.normalize(dimension);
        return instances.computeIfAbsent(normalized, this::createInstance);
    }

    private InstanceContainer createInstance(String dimension) {
        if (instanceManager == null) {
            InstanceContainer fallback = instances.get(MeshDimension.OVERWORLD);
            if (fallback != null) {
                return fallback;
            }
            throw new IllegalStateException("No InstanceManager available for dimension " + dimension);
        }
        RegistryKey<DimensionType> dimensionType = dimensionTypeFor(dimension);
        InstanceContainer instance = instanceManager.createInstanceContainer(dimensionType);
        // Keep Minestom LightingChunk here. The gateway still needs normal client-side
        // lighting in the streamed mesh world; replacing this with DynamicChunk makes
        // the entire rendered world look unlit/flat. Palette crash mitigation must be
        // handled narrowly around refresh/handoff ordering, not by disabling lighting.
        instance.setChunkSupplier(LightingChunk::new);
        instance.enableAutoChunkLoad(true);
        // Paper supplies periodic time updates per controlling session. Do not
        // broadcast a competing Minestom time packet to every mesh player.
        if (!config.worldEnvironmentSyncEnabled && config.backendPlayerSessionsEnabled && config.backendPlayerEnvironmentRelayEnabled) {
            instance.setTimeSynchronizationTicks(0);
        }
        System.out.println("[gateway] created client mesh instance for dimension " + dimension
                + " using Minestom dimension type " + dimensionTypeName(dimensionType));
        return instance;
    }

    private InstanceContainer createHoldInstance(String dimension) {
        if (instanceManager == null) {
            return ensureDimension(dimension);
        }
        RegistryKey<DimensionType> dimensionType = dimensionTypeFor(dimension);
        // Never let the holding world share Minestom's default AnvilLoader("world") with any mesh
        // instance. A shared disk loader can return stale/partial chunks and can also make first
        // spawn wait on world I/O. This world exists only to finish the client login safely.
        InstanceContainer instance = instanceManager.createInstanceContainer(dimensionType, IChunkLoader.noop());
        instance.setChunkSupplier(LightingChunk::new);
        instance.enableAutoChunkLoad(true);
        instance.setGenerator(new AuthorityHoldChunkGenerator());
        HoldSpawnReadiness readiness = prepareHoldSpawn(
                instance,
                dimension,
                new Pos(AuthorityHoldChunkGenerator.SPAWN_X, AuthorityHoldChunkGenerator.SPAWN_Y,
                        AuthorityHoldChunkGenerator.SPAWN_Z),
                true
        );
        // The complete supported first-spawn window now exists. Disable automatic retrieval so
        // Player#setInstance can never start an unexpected disk/generator load while the client is
        // waiting on the configuration-to-play transition.
        instance.enableAutoChunkLoad(false);

        System.out.println("[gateway] created authority hold instance for dimension " + dimension
                + " using Minestom dimension type " + dimensionTypeName(dimensionType)
                + " loader=noop-memory-only"
                + " requiredChunks=" + readiness.requiredChunks()
                + " loadedChunks=" + readiness.loadedChunks()
                + " relitChunks=" + readiness.relitChunks()
                + " cachedChunkPackets=" + readiness.cachedChunkPackets()
                + " radius=" + readiness.radius()
                + " totalElapsed=" + readiness.elapsedMillis() + "ms");
        return instance;
    }

    private HoldSpawnReadiness prepareHoldSpawn(InstanceContainer instance,
                                                String dimension,
                                                Pos spawnPosition,
                                                boolean initialPreparation) {
        long startedAt = System.currentTimeMillis();
        int configuredRadius = Math.max(0, config.authorityHoldPreloadRadiusChunks);
        int radius = Math.max(ServerFlag.CHUNK_VIEW_DISTANCE, configuredRadius);
        int centerChunkX = spawnPosition.chunkX();
        int centerChunkZ = spawnPosition.chunkZ();
        int required = (radius * 2 + 1) * (radius * 2 + 1);
        int missingBefore = 0;
        List<CompletableFuture<Chunk>> loads = new ArrayList<>();

        for (int chunkX = centerChunkX - radius; chunkX <= centerChunkX + radius; chunkX++) {
            for (int chunkZ = centerChunkZ - radius; chunkZ <= centerChunkZ + radius; chunkZ++) {
                Chunk existing = instance.getChunk(chunkX, chunkZ);
                if (existing == null || !existing.isLoaded()) {
                    missingBefore++;
                    loads.add(instance.loadChunk(chunkX, chunkZ));
                }
            }
        }
        if (!loads.isEmpty()) {
            CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).join();
        }

        List<Chunk> requiredChunks = new ArrayList<>(required);
        for (int chunkX = centerChunkX - radius; chunkX <= centerChunkX + radius; chunkX++) {
            for (int chunkZ = centerChunkZ - radius; chunkZ <= centerChunkZ + radius; chunkZ++) {
                Chunk chunk = instance.getChunk(chunkX, chunkZ);
                if (chunk != null && chunk.isLoaded()) {
                    requiredChunks.add(chunk);
                }
            }
        }

        int relit = 0;
        if (initialPreparation || missingBefore > 0) {
            relit = LightingChunk.relight(instance, requiredChunks).size();
        }

        // getFullDataPacket() returns a lazy CachedPacket. Force its PLAY-state body now, while no
        // player is waiting, so the first send does not serialize hundreds of lit chunks inline.
        int cachedPackets = 0;
        for (Chunk chunk : requiredChunks) {
            SendablePacket packet = chunk.getFullDataPacket();
            if (packet instanceof CachedPacket cachedPacket) {
                cachedPacket.body(ConnectionState.PLAY);
                if (cachedPacket.isValid()) {
                    cachedPackets++;
                }
            }
        }

        long elapsed = Math.max(0L, System.currentTimeMillis() - startedAt);
        HoldSpawnReadiness result = new HoldSpawnReadiness(
                dimension,
                radius,
                required,
                requiredChunks.size(),
                missingBefore,
                relit,
                cachedPackets,
                elapsed
        );
        if (!result.ready()) {
            throw new IllegalStateException("Authority hold instance is incomplete for " + dimension
                    + ": loaded=" + result.loadedChunks() + "/" + result.requiredChunks());
        }
        return result;
    }

    public record HoldSpawnReadiness(String dimension,
                                     int radius,
                                     int requiredChunks,
                                     int loadedChunks,
                                     int missingBefore,
                                     int relitChunks,
                                     int cachedChunkPackets,
                                     long elapsedMillis) {
        public boolean ready() {
            return loadedChunks == requiredChunks;
        }
    }

    private RegistryKey<DimensionType> dimensionTypeFor(String dimension) {
        String normalized = MeshDimension.normalize(dimension);
        if (!config.clientDimensionTypeSwitchingEnabled) {
            if (!MeshDimension.OVERWORLD.equals(normalized)) {
                System.out.println("[gateway] client dimension type switching disabled; using overworld client type for " + normalized);
            }
            return DimensionType.OVERWORLD;
        }
        if (MeshDimension.NETHER.equals(normalized)) {
            RegistryKey<DimensionType> found = dimensionTypeConstant("THE_NETHER", "NETHER", "NETHER_TYPE");
            if (found != null) return found;
            RegistryKey<DimensionType> created = registryKeyFor("minecraft:the_nether");
            if (created != null) return created;
        }
        if (MeshDimension.END.equals(normalized)) {
            RegistryKey<DimensionType> found = dimensionTypeConstant("THE_END", "END", "END_TYPE");
            if (found != null) return found;
            RegistryKey<DimensionType> created = registryKeyFor("minecraft:the_end");
            if (created != null) return created;
        }
        return DimensionType.OVERWORLD;
    }

    @SuppressWarnings("unchecked")
    private RegistryKey<DimensionType> dimensionTypeConstant(String... names) {
        for (String name : names) {
            try {
                java.lang.reflect.Field field = DimensionType.class.getField(name);
                Object value = field.get(null);
                RegistryKey<DimensionType> key = asRegistryKey(value);
                if (key != null) {
                    return key;
                }
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // Try the next known constant name. This avoids compile-time coupling to a
                // specific Minestom constant set while still using Nether/End types when present.
            }
        }
        return null;
    }

    /**
     * Builds vanilla dimension-type registry keys for Minestom versions that only expose
     * DimensionType.OVERWORLD as a public constant. This keeps the gateway from silently
     * using the overworld type for Nether/End client instances.
     */
    @SuppressWarnings("unchecked")
    private RegistryKey<DimensionType> registryKeyFor(String key) {
        RegistryKey<DimensionType> direct = registryKeyUsingStringFactory(key);
        if (direct != null) return direct;

        Object namespaceId = namespaceId(key);
        if (namespaceId != null) {
            RegistryKey<DimensionType> namespaced = registryKeyUsingNamespaceFactory(namespaceId);
            if (namespaced != null) return namespaced;
        }

        RegistryKey<DimensionType> constructed = registryKeyUsingConstructors(key, namespaceId);
        if (constructed != null) return constructed;

        System.out.println("[gateway] warning: could not construct Minestom dimension registry key for "
                + key + "; falling back to minecraft:overworld client dimension type. "
                + "RegistryKey static factories seen: " + registryKeyFactorySummary());
        return null;
    }

    private String registryKeyFactorySummary() {
        StringBuilder builder = new StringBuilder();
        for (Method method : RegistryKey.class.getMethods()) {
            if (!Modifier.isStatic(method.getModifiers())) continue;
            if (builder.length() > 0) builder.append(", ");
            builder.append(method.getName()).append('(');
            Class<?>[] parameterTypes = method.getParameterTypes();
            for (int i = 0; i < parameterTypes.length; i++) {
                if (i > 0) builder.append(',');
                builder.append(parameterTypes[i].getSimpleName());
            }
            builder.append(')');
        }
        return builder.length() == 0 ? "none" : builder.toString();
    }

    private RegistryKey<DimensionType> registryKeyUsingStringFactory(String key) {
        String[] methodNames = {
                "of", "from", "key", "create", "unsafeOf", "unsafe", "fromKey",
                "fromName", "fromNamespace", "fromNamespaceId"
        };
        for (String methodName : methodNames) {
            RegistryKey<DimensionType> result = invokeRegistryKeyStaticFactory(methodName, key);
            if (result != null) return result;
        }
        return null;
    }

    private RegistryKey<DimensionType> registryKeyUsingNamespaceFactory(Object namespaceId) {
        String[] methodNames = {
                "of", "from", "key", "create", "unsafeOf", "unsafe", "fromKey",
                "fromName", "fromNamespace", "fromNamespaceId"
        };
        for (String methodName : methodNames) {
            RegistryKey<DimensionType> result = invokeRegistryKeyStaticFactory(methodName, namespaceId);
            if (result != null) return result;
        }
        return null;
    }

    private RegistryKey<DimensionType> registryKeyUsingConstructors(String key, Object namespaceId) {
        for (Constructor<?> constructor : RegistryKey.class.getDeclaredConstructors()) {
            try {
                Class<?>[] types = constructor.getParameterTypes();
                if (types.length == 1 && types[0] == String.class) {
                    constructor.setAccessible(true);
                    return asRegistryKey(constructor.newInstance(key));
                }
                if (namespaceId != null && types.length == 1 && types[0].isAssignableFrom(namespaceId.getClass())) {
                    constructor.setAccessible(true);
                    return asRegistryKey(constructor.newInstance(namespaceId));
                }
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // Try another constructor/factory.
            }
        }
        return null;
    }

    private RegistryKey<DimensionType> invokeRegistryKeyStaticFactory(String methodName, Object argument) {
        for (Method method : RegistryKey.class.getMethods()) {
            if (!method.getName().equals(methodName)) continue;
            if (!Modifier.isStatic(method.getModifiers())) continue;
            if (method.getParameterCount() != 1) continue;
            Class<?> parameterType = method.getParameterTypes()[0];
            if (!parameterType.isAssignableFrom(argument.getClass())) continue;
            try {
                Object value = method.invoke(null, argument);
                RegistryKey<DimensionType> key = asRegistryKey(value);
                if (key != null) return key;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // Try the next overload.
            }
        }
        return null;
    }

    private Object namespaceId(String key) {
        String[] classNames = {
                "net.minestom.server.utils.NamespaceID",
                "net.minestom.server.utils.namespace.NamespaceID"
        };
        String[] methodNames = {"from", "of", "fromKey", "fromName", "fromNamespace", "fromNamespaceId"};
        for (String className : classNames) {
            try {
                Class<?> type = Class.forName(className);
                for (String methodName : methodNames) {
                    for (Method method : type.getMethods()) {
                        if (!method.getName().equals(methodName)) continue;
                        if (!Modifier.isStatic(method.getModifiers())) continue;
                        if (method.getParameterCount() != 1 || method.getParameterTypes()[0] != String.class) continue;
                        try {
                            return method.invoke(null, key);
                        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                            // Try the next method.
                        }
                    }
                }
            } catch (ClassNotFoundException | LinkageError ignored) {
                // Try the next known NamespaceID package.
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private RegistryKey<DimensionType> asRegistryKey(Object value) {
        if (value instanceof Optional<?> optional) {
            return optional.map(this::asRegistryKey).orElse(null);
        }
        if (value instanceof RegistryKey<?> key) {
            return (RegistryKey<DimensionType>) key;
        }
        return null;
    }

    private static String dimensionTypeName(RegistryKey<DimensionType> dimensionType) {
        if (dimensionType == null) {
            return "unknown";
        }
        String[] methods = {"name", "key", "namespace", "namespaceId", "value"};
        for (String methodName : methods) {
            try {
                Object value = dimensionType.getClass().getMethod(methodName).invoke(dimensionType);
                if (value != null) return String.valueOf(value);
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // Try another common accessor.
            }
        }
        return dimensionType.toString();
    }
}
