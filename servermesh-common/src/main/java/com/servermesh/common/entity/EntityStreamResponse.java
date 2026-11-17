package com.servermesh.common.entity;

import com.servermesh.common.world.MeshDimension;

import java.util.List;

public record EntityStreamResponse(
        String shardId,
        String dimension,
        List<MeshEntitySnapshot> entities
) {
    public EntityStreamResponse(String shardId, List<MeshEntitySnapshot> entities) {
        this(shardId, MeshDimension.OVERWORLD, entities);
    }

    public EntityStreamResponse {
        dimension = MeshDimension.normalize(dimension);
        entities = entities == null ? List.of() : List.copyOf(entities);
    }
}
