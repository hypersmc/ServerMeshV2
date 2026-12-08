package com.servermesh.paper.block;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlacementHingeTest {
    @Test void cursorSelectsBothHingesForAllFourFacings() {
        assertTrue(PlacementHinge.right(0,-1,0,0,false,false,.8f,.5f));
        assertFalse(PlacementHinge.right(0,-1,0,0,false,false,.2f,.5f));
        assertTrue(PlacementHinge.right(0,1,0,0,false,false,.2f,.5f));
        assertFalse(PlacementHinge.right(0,1,0,0,false,false,.8f,.5f));
        assertTrue(PlacementHinge.right(1,0,0,0,false,false,.5f,.8f));
        assertFalse(PlacementHinge.right(1,0,0,0,false,false,.5f,.2f));
        assertTrue(PlacementHinge.right(-1,0,0,0,false,false,.5f,.2f));
        assertFalse(PlacementHinge.right(-1,0,0,0,false,false,.5f,.8f));
    }

    @Test void neighbouringDoorOrObstructionOverridesCursor() {
        assertTrue(PlacementHinge.right(0,-1,0,0,true,false,.1f,.5f));
        assertFalse(PlacementHinge.right(0,-1,0,0,false,true,.9f,.5f));
        assertTrue(PlacementHinge.right(0,-1,0,2,false,false,.1f,.5f));
        assertFalse(PlacementHinge.right(0,-1,2,0,false,false,.9f,.5f));
    }
}
