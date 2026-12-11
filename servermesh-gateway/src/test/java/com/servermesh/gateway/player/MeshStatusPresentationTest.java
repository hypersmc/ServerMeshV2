package com.servermesh.gateway.player;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.servermesh.gateway.player.MeshStatusPresentation.Decision.*;

class MeshStatusPresentationTest {
    private static final PlayerMeshStatus.Status SWITCH = new PlayerMeshStatus.Status("Switching server","east","east",false);
    private static final PlayerMeshStatus.Status HOLD = new PlayerMeshStatus.Status("Reconnecting","offline","west",true);
    private static final PlayerMeshStatus.Status RESTORE = new PlayerMeshStatus.Status("Restoring world","chunks","west",true);
    private static final PlayerMeshStatus.Status BORDER = new PlayerMeshStatus.Status("Server unavailable","east","east",true);

    @Test void quickSeamlessTransferDoesNotFlashTitle() {
        var p = new MeshStatusPresentation();
        assertEquals(NONE, p.update(SWITCH,false,false,0));
        assertEquals(NONE, p.update(null,false,true,250));
    }

    @Test void longerTransferShowsAndCompletesOnlyOnce() {
        var p = new MeshStatusPresentation();
        assertEquals(NONE, p.update(SWITCH,false,false,0));
        assertEquals(SHOW, p.update(SWITCH,false,false,400));
        assertEquals(NONE, p.update(SWITCH,false,false,500));
        assertEquals(READY, p.update(null,false,true,600));
        assertEquals(NONE, p.update(null,false,true,900));
    }

    @Test void holdShowsImmediatelyRefreshesAndChangesStage() {
        var p = new MeshStatusPresentation();
        assertEquals(SHOW, p.update(HOLD,false,false,0));
        assertEquals(NONE, p.update(HOLD,false,false,500));
        assertEquals(SHOW, p.update(HOLD,false,false,1000));
        assertEquals(SHOW, p.update(RESTORE,false,false,1100));
        assertEquals(SHOW, p.update(SWITCH,false,false,1200));
        assertEquals(READY, p.update(null,false,true,1300));
    }

    @Test void blockedBorderAndInterruptedHoldNeverReportRecovery() {
        var p = new MeshStatusPresentation();
        assertEquals(SHOW, p.update(BORDER,true,true,0));
        assertEquals(CLEAR, p.update(null,false,true,1200));
        assertEquals(SHOW, p.update(HOLD,false,false,1300));
        assertEquals(CLEAR, p.update(null,false,false,1400));
    }
}
