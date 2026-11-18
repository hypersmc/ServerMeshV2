package com.servermesh.gateway.node;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.servermesh.gateway.config.GatewayConfig;
import com.servermesh.nodeapi.MeshNodeClient;

public final class NodeClientFactory {
    private NodeClientFactory() {}

    public static MeshNodeClient create(GatewayConfig config, ObjectMapper mapper) {
        String transport = config.nodeTransport == null || config.nodeTransport.isBlank()
                ? "http-json"
                : config.nodeTransport.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (transport) {
            case "http", "http-json" -> new HttpMeshNodeClient(mapper, config.chunkSnapshotBinaryTransportEnabled);
            default -> throw new IllegalArgumentException("Unsupported node transport: " + config.nodeTransport
                    + " (supported: http-json)");
        };
    }
}