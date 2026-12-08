package com.servermesh.common.world;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class BlockMutationResponseDoorStateTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void compactPairedDoorStatesSurviveTcpJsonRoundTrip() throws Exception {
        BlockDelta upper = new BlockDelta("west", "minecraft:overworld", 501, 5, 65, 6,
                "minecraft:oak_door[half=upper,open=true]", "door-upper", 123);
        BlockDelta lower = new BlockDelta("west", "minecraft:overworld", 502, 5, 64, 6,
                "minecraft:oak_door[half=lower,open=true]", "door-lower", 124);
        BlockMutationResponse response = BlockMutationResponse.ok(
                "Paper door open", null, List.of(upper, lower));
        BlockMutationResponse roundTrip = JSON.readValue(
                JSON.writeValueAsBytes(response), BlockMutationResponse.class);
        assertEquals(response, roundTrip);
        assertNull(roundTrip.snapshot(), "never ship a full chunk to acknowledge one door interaction");
        assertEquals(2, roundTrip.authoritativeBlocks().size());
    }

    @Test
    void oldAckWithoutAuthoritativeBlocksStillLoads() throws Exception {
        BlockMutationResponse old = JSON.readValue(
                "{\"ok\":true,\"message\":\"ok\",\"snapshot\":null}",
                BlockMutationResponse.class);
        assertTrue(old.ok());
        assertTrue(old.authoritativeBlocks().isEmpty());
        assertTrue(BlockMutationResponse.fail("blocked").authoritativeBlocks().isEmpty());
    }
}
