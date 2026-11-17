package com.servermesh.paper.blockentity;

import org.bukkit.Material;
import org.bukkit.block.Block;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PaperBlockEntityServiceFastPathTest {

    @Test
    void ordinaryTerrainDoesNotReadBlockStateOrAllocateRevisions() {
        AtomicLong revisionSequence = new AtomicLong();
        PaperBlockEntityService service = service(revisionSequence);
        for (Material material : new Material[] {
                Material.STONE, Material.DIRT, Material.GRASS_BLOCK,
                Material.DEEPSLATE, Material.OAK_LOG, Material.WATER
        }) {
            AtomicInteger stateReads = new AtomicInteger();
            assertNull(service.blockEntitySnapshot(block(material, stateReads)));
            assertEquals(0, stateReads.get(), material + " should not read BlockState");
            assertEquals(0L, revisionSequence.get(), material + " should not allocate a revision");
        }
    }

    @Test
    void SupportedSignsAndContainersStillReachBlockStateAndRevisionLogic() {
        for (Material material : new Material[] {
                Material.OAK_SIGN, Material.OAK_WALL_SIGN,
                Material.OAK_HANGING_SIGN, Material.OAK_WALL_HANGING_SIGN,
                Material.CHEST, Material.BARREL, Material.HOPPER
        }) {
            AtomicLong revisionSequence = new AtomicLong();
            AtomicInteger stateReads = new AtomicInteger();
            // No actual tile entity is supplied: exercise only the fast-path gate.
            assertNull(service(revisionSequence).blockEntitySnapshot(block(material, stateReads)));
            assertEquals(1, stateReads.get(), material + " should read BlockState");
            assertEquals(1L, revisionSequence.get(), material + " should allocate a revision");
        }
    }

    private static PaperBlockEntityService service(AtomicLong revisionSequence) {
        return new PaperBlockEntityService(
                null, null, null, null, null, null, null,
                revisionSequence, null, null, null, null, null);
    }

    private static Block block(Material material, AtomicInteger stateReads) {
        return (Block) Proxy.newProxyInstance(
                Block.class.getClassLoader(),
                new Class<?>[] { Block.class },
                (proxy, method, args) -> switch (method.getName()) {
                    case "getType" -> material;
                    case "getState" -> {
                        stateReads.incrementAndGet();
                        yield null;
                    }
                    case "getX", "getY", "getZ" -> 0;
                    case "toString" -> "TestBlock[" + material + "]";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw new AssertionError("Unexpected Block method: " + method.getName());
                });
    }
}
