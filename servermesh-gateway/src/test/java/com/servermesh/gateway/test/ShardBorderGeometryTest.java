package com.servermesh.gateway.test;

import com.servermesh.common.routing.RegionBounds;
import com.servermesh.common.routing.ShardRoute;
import com.servermesh.gateway.routing.RegionDirectory;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ShardBorderGeometryTest {
    private static final String DIM = "minecraft:overworld";
    private ShardRoute route(String name,int min,int max,int zmin,int zmax) {
        return new ShardRoute(name,"",new RegionBounds(min,max,zmin,zmax),DIM);
    }
    @Test void negativeInclusiveWestEndsAtZero() {
        var d = new RegionDirectory(List.of(route("west",-100,-1,-50,50),route("east",0,100,-50,50)));
        var seam = ShardBorderGeometry.edges(d,DIM).stream()
                .filter(e -> e.xAxis() && e.negative().equals("west") && e.positive().equals("east")).findFirst().orElseThrow();
        assertEquals(0,seam.fixed());
        assertEquals(2.5,seam.distance(-2.5,0),.0001);
    }
    @Test void overlapUsesMostSpecificRoute() {
        var d = new RegionDirectory(List.of(route("outer",-100,100,-100,100),route("inner",0,9,0,9)));
        var edges = ShardBorderGeometry.edges(d,DIM);
        assertTrue(edges.stream().anyMatch(e -> e.xAxis() && e.fixed()==0 && e.negative().equals("outer") && e.positive().equals("inner")));
        assertTrue(edges.stream().anyMatch(e -> !e.xAxis() && e.fixed()==10 && e.negative().equals("inner") && e.positive().equals("outer")));
    }
    @Test void gapIsNotASeamBetweenTwoShards() {
        var d = new RegionDirectory(List.of(route("west",-10,-2,-10,10),route("east",2,10,-10,10)));
        assertFalse(ShardBorderGeometry.edges(d,DIM).stream().anyMatch(e -> e.negative().equals("west") && e.positive().equals("east")));
    }
}
