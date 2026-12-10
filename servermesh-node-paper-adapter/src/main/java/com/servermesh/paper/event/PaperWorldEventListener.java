package com.servermesh.paper.event;

import com.servermesh.common.blockentity.BlockEntityDelta;
import com.servermesh.paper.blockentity.PaperBlockEntityService;
import com.servermesh.paper.config.PaperNodeConfig;
import com.servermesh.paper.entity.PaperEntityService;
import com.servermesh.paper.live.PaperLiveDeltaService;

import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Directional;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.MoistureChangeEvent;
import org.bukkit.event.block.SpongeAbsorbEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.plugin.Plugin;

import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * Bukkit event listener for Paper world/container updates that need to be mirrored to the gateway.
 */
public final class PaperWorldEventListener implements Listener {
    private static final BlockFace[] REDSTONE_NEIGHBOR_FACES = {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
    };

    private final Supplier<PaperNodeConfig> configSupplier;
    private final PaperBlockEntityService blockEntities;
    private final PaperEntityService entities;
    private final PaperLiveDeltaService liveDeltas;
    private final BiConsumer<Integer, Integer> chunkDirtyMarker;
    private final BlockRevisionRemover blockRevisionRemover;
    private final ChunkToucher chunkToucher;

    public PaperWorldEventListener(
            Plugin plugin,
            Supplier<PaperNodeConfig> configSupplier,
            PaperBlockEntityService blockEntities,
            PaperEntityService entities,
            PaperLiveDeltaService liveDeltas,
            BiConsumer<Integer, Integer> chunkDirtyMarker,
            BlockRevisionRemover blockRevisionRemover,
            ChunkToucher chunkToucher
    ) {
        this.configSupplier = configSupplier;
        this.blockEntities = blockEntities;
        this.entities = entities;
        this.liveDeltas = liveDeltas;
        this.chunkDirtyMarker = chunkDirtyMarker;
        this.blockRevisionRemover = blockRevisionRemover;
        this.chunkToucher = chunkToucher;
    }

    private boolean inConfiguredWorld(org.bukkit.block.Block block) {
        return block != null && config().worldName.equals(block.getWorld().getName());
    }

    // Native use-on is intentionally limited to the owning shard. Also enforce
    // ownership here in case vanilla places a different/multi-block structure
    // from the actual held stack instead of the gateway's shadow item.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardNativeBlockPlace(BlockPlaceEvent event) {
        if (!inConfiguredWorld(event.getBlockPlaced())) return;
        if (!config().ownsBlockStrict(event.getBlockPlaced().getX(), event.getBlockPlaced().getZ())) {
            event.setCancelled(true);
            return;
        }
        if (event instanceof BlockMultiPlaceEvent multi) {
            for (var state : multi.getReplacedBlockStates()) {
                if (!config().ownsBlockStrict(state.getX(), state.getZ())) {
                    event.setCancelled(true);
                    return;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void guardNativeBlockUse(PlayerInteractEvent event) {
        var block = event.getClickedBlock();
        if (inConfiguredWorld(block) && !config().ownsBlockStrict(block.getX(), block.getZ())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperBlockUse(PlayerInteractEvent event) {
        var block = event.getClickedBlock();
        if (inConfiguredWorld(block)) {
            liveDeltas.schedulePhysicsNeighborhood(block);
            if (event.getAction() == org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) {
                liveDeltas.scheduleLiveBlockEntityDelta(block, "paper-native-use");
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperBlockPhysics(BlockPhysicsEvent event) {
        if (inConfiguredWorld(event.getBlock())) liveDeltas.schedulePhysicsNeighborhood(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperMoistureChange(MoistureChangeEvent event) {
        if (inConfiguredWorld(event.getBlock())) liveDeltas.schedulePhysicsNeighborhood(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperSpongeAbsorb(SpongeAbsorbEvent event) {
        if (!inConfiguredWorld(event.getBlock())) return;
        liveDeltas.schedulePhysicsNeighborhood(event.getBlock());
        for (var state : event.getBlocks()) liveDeltas.schedulePhysicsNeighborhood(state.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperPistonExtend(BlockPistonExtendEvent event) {
        if (!inConfiguredWorld(event.getBlock())) return;
        liveDeltas.schedulePistonAnimation(event.getBlock(), event.getBlocks(), true);
        liveDeltas.schedulePhysicsNeighborhood(event.getBlock());
        for (var moved : event.getBlocks()) {
            liveDeltas.schedulePhysicsNeighborhood(moved);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperPistonRetract(BlockPistonRetractEvent event) {
        if (!inConfiguredWorld(event.getBlock())) return;
        liveDeltas.schedulePistonAnimation(event.getBlock(), event.getBlocks(), false);
        liveDeltas.schedulePhysicsNeighborhood(event.getBlock());
        for (var moved : event.getBlocks()) {
            liveDeltas.schedulePhysicsNeighborhood(moved);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperBlockPlace(BlockPlaceEvent event) {
        markChunkDirty(event.getBlock().getChunk().getX(), event.getBlock().getChunk().getZ());
        liveDeltas.scheduleLiveBlockDelta(event.getBlock(), "paper-block-place");
        liveDeltas.scheduleLiveBlockEntityDelta(event.getBlock(), "paper-block-place");
        if (inConfiguredWorld(event.getBlock())) {
            liveDeltas.schedulePhysicsNeighborhood(event.getBlock());
            if (event.getBlock().getBlockData() instanceof org.bukkit.block.data.type.Stairs)
                liveDeltas.scheduleSettledStairs(event.getBlock());
            if (event instanceof BlockMultiPlaceEvent multi) {
                for (var state : multi.getReplacedBlockStates()) liveDeltas.schedulePhysicsNeighborhood(state.getBlock());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperBlockBreak(BlockBreakEvent event) {
        markChunkDirty(event.getBlock().getChunk().getX(), event.getBlock().getChunk().getZ());
        blockRevisionRemover.remove(event.getBlock().getX(), event.getBlock().getY(), event.getBlock().getZ());
        liveDeltas.publishBlockEntityDelta(BlockEntityDelta.remove(
                config().shardId,
                config().dimension,
                liveDeltas.nextBlockEntityDeltaSequence(),
                event.getBlock().getX(),
                event.getBlock().getY(),
                event.getBlock().getZ(),
                "paper-block-break"));
        liveDeltas.scheduleLiveBlockDelta(event.getBlock(), "paper-block-break");
        if (inConfiguredWorld(event.getBlock())) {
            liveDeltas.schedulePhysicsNeighborhood(event.getBlock());
            if (event.getBlock().getBlockData() instanceof org.bukkit.block.data.type.Stairs)
                liveDeltas.scheduleSettledStairs(event.getBlock());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperItemSpawn(ItemSpawnEvent event) {
        entities.publishItemSpawn(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperSignChange(SignChangeEvent event) {
        markChunkDirty(event.getBlock().getChunk().getX(), event.getBlock().getChunk().getZ());
        liveDeltas.scheduleLiveBlockEntityDelta(event.getBlock(), "paper-sign-change");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperInventoryClick(org.bukkit.event.inventory.InventoryClickEvent event) {
        liveDeltas.scheduleContainerDeltaFromInventory(event.getInventory(), "paper-container-click");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperInventoryDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        liveDeltas.scheduleContainerDeltaFromInventory(event.getInventory(), "paper-container-drag");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperFurnaceBurn(org.bukkit.event.inventory.FurnaceBurnEvent event) {
        blockEntities.recordFurnaceBurn(event.getBlock(), event.getBurnTime());
        liveDeltas.scheduleLiveBlockEntityDelta(event.getBlock(), "paper-furnace-burn");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperFurnaceStartSmelt(org.bukkit.event.inventory.FurnaceStartSmeltEvent event) {
        liveDeltas.scheduleLiveBlockEntityDelta(event.getBlock(), "paper-furnace-start-smelt");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperFurnaceSmelt(org.bukkit.event.inventory.FurnaceSmeltEvent event) {
        liveDeltas.scheduleLiveBlockEntityDelta(event.getBlock(), "paper-furnace-smelt");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperBrew(org.bukkit.event.inventory.BrewEvent event) {
        liveDeltas.scheduleBrewingStandBlockEntityDeltas(event.getBlock(), "paper-brewing-stand-brew");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperBrewingFuel(org.bukkit.event.inventory.BrewingStandFuelEvent event) {
        liveDeltas.scheduleBrewingStandBlockEntityDeltas(event.getBlock(), "paper-brewing-stand-fuel");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperBlockDispense(BlockDispenseEvent event) {
        org.bukkit.block.Block source = event.getBlock();
        if (source == null) {
            return;
        }
        liveDeltas.scheduleLiveBlockDelta(source, "paper-block-dispense-source");
        liveDeltas.scheduleContainerDeltaFromBlock(source, "paper-block-dispense-container");
        org.bukkit.block.Block target = dispenserTargetBlock(source);
        if (target != null) {
            liveDeltas.scheduleLiveBlockDelta(target, "paper-block-dispense-target");
            liveDeltas.schedulePhysicsResync(target.getX(), target.getY(), target.getZ(), "paper-block-dispense-target-resync");
            entities.scheduleNearbyItemEntityDeltas(target.getX(), target.getY(), target.getZ(), "paper-block-dispense-items");
        } else {
            entities.scheduleNearbyItemEntityDeltas(source.getX(), source.getY(), source.getZ(), "paper-block-dispense-items");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperBlockRedstone(BlockRedstoneEvent event) {
        org.bukkit.block.Block block = event.getBlock();
        if (block == null) {
            return;
        }
        if (inConfiguredWorld(block)) liveDeltas.schedulePhysicsNeighborhood(block);
        liveDeltas.scheduleCrafterDeltaIfPresent(block, "paper-redstone-crafter-self");
        for (BlockFace face : REDSTONE_NEIGHBOR_FACES) {
            liveDeltas.scheduleCrafterDeltaIfPresent(block.getRelative(face), "paper-redstone-crafter-neighbor");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPaperInventoryClose(InventoryCloseEvent event) {
        liveDeltas.scheduleContainerDeltaFromInventory(event.getInventory(), "paper-container-close");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperEntityChangeBlock(EntityChangeBlockEvent event) {
        markChunkDirty(event.getBlock().getChunk().getX(), event.getBlock().getChunk().getZ());
        touchChunk(event.getBlock().getChunk().getX(), event.getBlock().getChunk().getZ(), "entity-change-block");
        liveDeltas.scheduleLiveBlockDelta(event.getBlock(), "paper-entity-change-block");
        liveDeltas.schedulePhysicsResync(event.getBlock().getX(), event.getBlock().getY(), event.getBlock().getZ(), "paper-entity-change-block-resync");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPaperBlockFromTo(BlockFromToEvent event) {
        markChunkDirty(event.getBlock().getChunk().getX(), event.getBlock().getChunk().getZ());
        markChunkDirty(event.getToBlock().getChunk().getX(), event.getToBlock().getChunk().getZ());
        touchChunk(event.getBlock().getChunk().getX(), event.getBlock().getChunk().getZ(), "block-from-to");
        touchChunk(event.getToBlock().getChunk().getX(), event.getToBlock().getChunk().getZ(), "block-from-to");
        liveDeltas.scheduleLiveBlockDelta(event.getBlock(), "paper-block-from-to-source");
        liveDeltas.scheduleLiveBlockDelta(event.getToBlock(), "paper-block-from-to-target");
    }

    private org.bukkit.block.Block dispenserTargetBlock(org.bukkit.block.Block source) {
        if (source == null) {
            return null;
        }
        BlockData data = source.getBlockData();
        if (!(data instanceof Directional directional)) {
            return null;
        }
        return source.getRelative(directional.getFacing());
    }

    private PaperNodeConfig config() {
        return configSupplier.get();
    }

    private void markChunkDirty(int chunkX, int chunkZ) {
        if (chunkDirtyMarker != null) {
            chunkDirtyMarker.accept(chunkX, chunkZ);
        }
    }

    private void touchChunk(int chunkX, int chunkZ, String reason) {
        if (chunkToucher != null) {
            chunkToucher.touch(chunkX, chunkZ, reason);
        }
    }

    @FunctionalInterface
    public interface BlockRevisionRemover {
        void remove(int x, int y, int z);
    }

    @FunctionalInterface
    public interface ChunkToucher {
        void touch(int chunkX, int chunkZ, String reason);
    }
}
