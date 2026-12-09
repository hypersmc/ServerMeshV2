package com.servermesh.paper.command;

import com.servermesh.common.routing.RegionBounds;
import org.junit.jupiter.api.Test;
import java.util.HashSet;
import static org.junit.jupiter.api.Assertions.*;

class ParityPlatformLayoutTest {
    @Test void allStationsAndSupportsStayWithinFootprint() {
        var seen = new HashSet<String>();
        for (var station : ParityPlatformLayout.stations()) {
            assertTrue(station.dx()-1>=0 && station.dx()+2<ParityPlatformLayout.WIDTH);
            assertTrue(station.dz()-2>=0 && station.dz()+1<ParityPlatformLayout.DEPTH);
            assertTrue(seen.add(station.dx()+":"+station.dz()));
        }
        assertTrue(seen.size()>100);
    }
    @Test void exactBoundaryFitAndOverflowAreChecked() {
        int width=ParityPlatformLayout.WIDTH, depth=ParityPlatformLayout.DEPTH;
        var bounds=new RegionBounds(-width,-1,0,depth-1);
        assertTrue(ParityPlatformLayout.fits(bounds,-width,0));
        assertFalse(ParityPlatformLayout.fits(bounds,-width+1,0));
        assertFalse(ParityPlatformLayout.fits(bounds,-width,1));
        assertFalse(ParityPlatformLayout.fits(new RegionBounds(Integer.MAX_VALUE-5,Integer.MAX_VALUE,0,depth),Integer.MAX_VALUE-1,0));
    }
    @Test void dangerousActivePortalsRequireManualSetup() {
        assertTrue(ParityPlatformLayout.manualOnly("END_GATEWAY"));
        assertTrue(ParityPlatformLayout.manualOnly("NETHER_PORTAL"));
        assertFalse(ParityPlatformLayout.manualOnly("CHEST"));
    }
}
