package com.servermesh.common.world;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BlockMutationRequestInventoryAuthorityTest {
    @Test
    void paperPlacementCarriesActualHandAndAuthorityOverTcpJson() throws Exception {
        BlockMutationRequest request = new BlockMutationRequest(
                UUID.randomUUID(), 18L, BlockMutationRequest.PLACE,
                "minecraft:overworld", 16, 64, 32, "minecraft:air",
                "UP", 90f, 0.5f, 1f, 0.5f, false, false,
                false, "OFF_HAND", true);
        BlockMutationRequest decoded = new ObjectMapper().readValue(
                new ObjectMapper().writeValueAsBytes(request), BlockMutationRequest.class);
        assertEquals(request, decoded);
        assertEquals("OFF_HAND", decoded.placementHand());
        assertTrue(decoded.paperInventoryAuthority());
        assertEquals("minecraft:air", decoded.block(),
                "Gateway's stale shadow item is a hint only; Paper derives held block type");
    }

    @Test
    void nativeBreakCarriesPaperInventoryAuthorityWithoutChangingWireShape() throws Exception {
        BlockMutationRequest request = new BlockMutationRequest(
                UUID.randomUUID(), 19L, BlockMutationRequest.BREAK,
                "minecraft:overworld", 16, 64, 32, "minecraft:air",
                null, 90f, .5f, .5f, .5f, false, false, false, "MAIN_HAND", true);
        ObjectMapper mapper = new ObjectMapper();
        BlockMutationRequest decoded = mapper.readValue(mapper.writeValueAsBytes(request), BlockMutationRequest.class);
        assertEquals(request, decoded);
        assertTrue(decoded.paperInventoryAuthority());
        assertFalse(decoded.dropItems(), "creative native breaks must not drop ordinary block loot");
    }

    @Test
    void legacyMutationsDoNotClaimPaperInventoryAuthority() {
        BlockMutationRequest oldRequest = new BlockMutationRequest(
                UUID.randomUUID(), 11L, BlockMutationRequest.PLACE,
                "minecraft:overworld", 3, 70, 5, "minecraft:stone",
                "UP", 0f, 0f, 0f, 0f, false, false, false);
        assertFalse(oldRequest.paperInventoryAuthority());
        assertEquals("", oldRequest.placementHand());
    }

    @Test
    void missingHandInOldWireDefaultsToEmptyRatherThanImpersonatingPaper() throws Exception {
        BlockMutationRequest decoded = new ObjectMapper().readValue("""
                {"playerId":"00000000-0000-0000-0000-000000000001",
                 "sequence":1,"action":"PLACE","dimension":"minecraft:overworld",
                 "blockX":1,"y":64,"blockZ":3,"block":"minecraft:stone",
                 "blockFace":"UP","playerYaw":0,"cursorX":0,"cursorY":0,"cursorZ":0,
                 "insideBlock":false,"dropItems":false,"includeSnapshot":false}
                """, BlockMutationRequest.class);
        assertFalse(decoded.paperInventoryAuthority());
        assertEquals("", decoded.placementHand());
    }
}
