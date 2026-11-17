package com.servermesh.gateway.world;

import net.minestom.server.instance.block.Block;
import net.minestom.server.instance.generator.GenerationUnit;
import net.minestom.server.instance.generator.Generator;

import org.jetbrains.annotations.NotNull;

/**
 * Local-only terrain used while a player's authoritative Paper shard is unavailable.
 *
 * This instance is never authoritative and is never written back to Paper. It only gives the
 * vanilla client a complete chunk and solid floor so login can finish instead of remaining on
 * "Loading terrain" while ServerMesh protects the player's real saved position.
 */
public final class AuthorityHoldChunkGenerator implements Generator {
    public static final double SPAWN_X = 0.5D;
    public static final double SPAWN_Y = 65.0D;
    public static final double SPAWN_Z = 0.5D;

    @Override
    public void generate(@NotNull GenerationUnit unit) {
        // Keep the generated terrain tiny but give the client an ordinary non-empty section with a
        // visible surface. The full view-distance area is generated once at gateway startup and then
        // reused by all held players; held entities are hidden from one another.
        unit.modifier().fillHeight(61, 64, Block.STONE);
        unit.modifier().fillHeight(64, 65, Block.SMOOTH_STONE);
    }
}
