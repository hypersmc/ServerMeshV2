package com.servermesh.paper.command;

import com.servermesh.common.routing.RegionBounds;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Version-independent fixture catalogue. Material availability is resolved on the running Paper. */
final class ParityPlatformLayout {
    static final int COLUMNS = 8, PITCH = 6, WIDTH = COLUMNS * PITCH;
    record Group(String name, List<String> materials) {}
    record Station(String category, String material, int dx, int dz) {}

    private static Group group(String name, String names) {
        return new Group(name, List.of(names.split(" ")));
    }

    private static final List<Group> GROUPS = List.of(
        group("GUI", "ANVIL CHIPPED_ANVIL DAMAGED_ANVIL BARREL BEACON BREWING_STAND CARTOGRAPHY_TABLE CHEST DOUBLE_CHEST TRAPPED_CHEST ENDER_CHEST COPPER_CHEST CRAFTING_TABLE ENCHANTING_TABLE FURNACE BLAST_FURNACE SMOKER GRINDSTONE LECTERN LOOM SHULKER_BOX WHITE_SHULKER_BOX OAK_SIGN OAK_WALL_SIGN OAK_HANGING_SIGN SMITHING_TABLE STONECUTTER"),
        group("Utility", "WHITE_BANNER BEEHIVE BEE_NEST RED_BED BELL BOOKSHELF CAKE CANDLE_CAKE CAMPFIRE SOUL_CAMPFIRE CAULDRON WATER_CAULDRON LAVA_CAULDRON POWDER_SNOW_CAULDRON CHISELED_BOOKSHELF COMPOSTER CONDUIT COPPER_GOLEM_STATUE DECORATED_POT END_GATEWAY END_PORTAL END_PORTAL_FRAME FARMLAND FLETCHING_TABLE FLOWER_POT POTTED_DANDELION FROSTED_ICE PLAYER_HEAD SKELETON_SKULL HEAVY_CORE JUKEBOX LADDER LODESTONE SPAWNER NETHER_PORTAL RESPAWN_ANCHOR SCAFFOLDING OAK_SHELF SPONGE WET_SPONGE SUSPICIOUS_GRAVEL SUSPICIOUS_SAND TNT TRIAL_SPAWNER VAULT"),
        group("Redstone", "OAK_BUTTON STONE_BUTTON POLISHED_BLACKSTONE_BUTTON COPPER_BULB CRAFTER DAYLIGHT_DETECTOR DISPENSER DROPPER OAK_DOOR IRON_DOOR COPPER_DOOR HONEY_BLOCK HOPPER LEVER LIGHTNING_ROD NOTE_BLOCK OBSERVER PISTON STICKY_PISTON OAK_PRESSURE_PLATE STONE_PRESSURE_PLATE POLISHED_BLACKSTONE_PRESSURE_PLATE HEAVY_WEIGHTED_PRESSURE_PLATE LIGHT_WEIGHTED_PRESSURE_PLATE RAIL ACTIVATOR_RAIL DETECTOR_RAIL POWERED_RAIL REDSTONE_LAMP REDSTONE_WIRE COMPARATOR REPEATER REDSTONE_TORCH REDSTONE_WALL_TORCH SLIME_BLOCK TARGET OAK_TRAPDOOR IRON_TRAPDOOR COPPER_TRAPDOOR OAK_FENCE_GATE TRIPWIRE_HOOK TRIPWIRE"),
        group("Special", "BARRIER COMMAND_BLOCK CHAIN_COMMAND_BLOCK REPEATING_COMMAND_BLOCK JIGSAW LIGHT PETRIFIED_OAK_SLAB STRUCTURE_BLOCK STRUCTURE_VOID TEST_BLOCK TEST_INSTANCE_BLOCK"),
        group("Placement", "OAK_STAIRS OAK_SLAB OAK_LOG LARGE_FERN SUNFLOWER TALL_GRASS LILAC LANTERN SOUL_LANTERN")
    );
    private static final Set<String> MANUAL = Set.of("END_GATEWAY","END_PORTAL","NETHER_PORTAL","SPAWNER","TRIAL_SPAWNER","FROSTED_ICE","TRIPWIRE","TEST_INSTANCE_BLOCK");
    static final int DEPTH = GROUPS.stream().mapToInt(g -> (g.materials().size()+COLUMNS-1)/COLUMNS).sum()*PITCH;

    static List<Group> groups() { return GROUPS; }
    static boolean manualOnly(String key) { return MANUAL.contains(key); }
    static List<Station> stations() {
        var stations = new ArrayList<Station>();
        int row = 0;
        for (Group group : GROUPS) {
            for (int i=0;i<group.materials().size();i++) {
                stations.add(new Station(group.name(),group.materials().get(i),2+(i%COLUMNS)*PITCH,3+(row+i/COLUMNS)*PITCH));
            }
            row += (group.materials().size()+COLUMNS-1)/COLUMNS;
        }
        return List.copyOf(stations);
    }
    static boolean fits(RegionBounds bounds,int x,int z) {
        return x>=bounds.minX() && z>=bounds.minZ()
                && (long)x+WIDTH-1<=bounds.maxX() && (long)z+DEPTH-1<=bounds.maxZ();
    }
}
