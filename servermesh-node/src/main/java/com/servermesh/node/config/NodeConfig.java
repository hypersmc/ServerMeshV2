package com.servermesh.node.config;

import com.servermesh.common.entity.MeshEntitySnapshot;
import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.world.MeshDimension;

import java.util.ArrayList;
import java.util.List;

public final class NodeConfig {
    public String shardId = "west";
    public String dimension = MeshDimension.OVERWORLD;
    public String host = "127.0.0.1";
    public int controlPort = 25610;
    public RegionBounds bounds = new RegionBounds(-30000000, -1, -30000000, 30000000);

    /** Enable shard -> gateway persistent JSON-lines status transport. */
    public boolean persistentTransportEnabled = true;

    /** Gateway persistent transport host. */
    public String gatewayTransportHost = "127.0.0.1";

    /** Gateway persistent transport port. */
    public int gatewayTransportPort = 25700;

    /** How often this node pushes STATUS snapshots to the gateway. */
    public long persistentStatusIntervalMillis = 500L;

    /** Required shared native TCP HMAC secret, independent of the shard's mTLS identity. */
    public String nativeChunkTransportSharedSecret = "";

    /** Visual-only block layers used by the prototype chunk data provider. */
    public String baseBlock = "minecraft:stone";
    public String subsurfaceBlock = "minecraft:dirt";
    public String surfaceBlock = "minecraft:grass_block";
    public int baseFromY = 0;
    public int subsurfaceFromY = 78;
    public int surfaceY = 80;

    /** Allow the node to answer chunks slightly outside its hard region for overlap testing. */
    public int overlapChunks = 2;

    /** Demo semantic entities owned by this shard and streamed by the gateway. */
    public List<MeshEntitySnapshot> testEntities = new ArrayList<>();

    /**
     * Prototype-only movement for demo entities. This proves that shard-owned
     * entities can continuously change position and have the gateway stream the
     * movement into one client-facing world.
     */
    public boolean demoEntityMotionEnabled = true;
    public double demoEntityMotionRadiusBlocks = 4.0D;
    public long demoEntityMotionPeriodMillis = 6000L;

    /**
     * Prototype-only: allow demo entities to leave this shard's hard bounds so
     * the gateway can prove cross-shard entity authority handoff. Production
     * movement would be driven by real AI/physics instead of this demo loop.
     */
    public boolean demoEntityMotionCanCrossShardBounds = false;
}
