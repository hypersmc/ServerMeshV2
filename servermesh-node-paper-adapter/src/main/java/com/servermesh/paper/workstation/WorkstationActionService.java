package com.servermesh.paper.workstation;

import com.servermesh.common.blockentity.BlockEntityItemSnapshot;
import com.servermesh.common.workstation.WorkstationActionRequest;
import com.servermesh.common.workstation.WorkstationActionResponse;
import com.servermesh.common.workstation.WorkstationDataCodec;
import com.servermesh.common.workstation.WorkstationSnapshot;
import com.servermesh.common.workstation.WorkstationRecipeOption;
import com.servermesh.paper.config.PaperNodeConfig;
import com.servermesh.paper.item.PaperItemStackCodec;

import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.Beacon;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemCraftResult;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.SmithingRecipe;
import org.bukkit.inventory.SmithingTransformRecipe;
import org.bukkit.inventory.SmithingTrimRecipe;
import org.bukkit.inventory.StonecuttingRecipe;
import org.bukkit.inventory.meta.BannerMeta;
import org.bukkit.inventory.meta.ArmorMeta;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.inventory.meta.trim.TrimMaterial;
import org.bukkit.inventory.meta.trim.TrimPattern;
import org.bukkit.block.banner.Pattern;
import org.bukkit.block.banner.PatternType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.function.LongSupplier;

/**
 * Paper-authoritative implementation of transient workstation/menu behavior.
 */
public final class WorkstationActionService {
    private final JavaPlugin plugin;
    private final Supplier<PaperNodeConfig> configSupplier;
    private final WorldSupplier worldSupplier;
    private final ChunkToucher chunkToucher;
    private final BlockDataCommandDispatcher dataCommandDispatcher;
    private final LongSupplier revisionSequence;
    private final Map<Long, BeaconSelectionState> beaconSelections = new ConcurrentHashMap<>();

    public WorkstationActionService(JavaPlugin plugin,
                                    Supplier<PaperNodeConfig> configSupplier,
                                    WorldSupplier worldSupplier,
                                    ChunkToucher chunkToucher,
                                    BlockDataCommandDispatcher dataCommandDispatcher,
                                    LongSupplier revisionSequence) {
        this.plugin = plugin;
        this.configSupplier = configSupplier;
        this.worldSupplier = worldSupplier;
        this.chunkToucher = chunkToucher;
        this.dataCommandDispatcher = dataCommandDispatcher;
        this.revisionSequence = revisionSequence;
    }

    public interface WorldSupplier {
        World get();
    }

    public interface ChunkToucher {
        void touch(int chunkX, int chunkZ, String reason);
    }

    public interface BlockDataCommandDispatcher {
        boolean dispatch(org.bukkit.block.Block block, String command, String debugCategory);
    }

    public void clearBeaconSelection(long positionKey) {
        beaconSelections.remove(positionKey);
    }

    private PaperNodeConfig config() {
        return configSupplier.get();
    }

    private World world() {
        return worldSupplier.get();
    }

    private static long positionKey(int x, int y, int z) {
        long lx = ((long) x & 0x3ffffffL) << 38;
        long lz = ((long) z & 0x3ffffffL) << 12;
        long ly = (long) y & 0xfffL;
        return lx | lz | ly;
    }

    private boolean isBeaconTraceRequest(WorkstationActionRequest request) {
        if (request == null || !beaconWorkstationDebug()) {
            return false;
        }
        String type = request.blockType() == null ? "" : request.blockType().toLowerCase(Locale.ROOT);
        return "minecraft:beacon".equals(type) || WorkstationActionRequest.ACTION_BEACON_CONFIRM.equals(request.action());
    }

    private boolean beaconWorkstationDebug() {
        return config() != null && config().beaconWorkstationDebug;
    }

    private void beaconDebugInfo(String message) {
        if (beaconWorkstationDebug()) {
            plugin.getLogger().info(message);
        }
    }

    private void beaconDebugWarning(String message) {
        if (beaconWorkstationDebug()) {
            plugin.getLogger().warning(message);
        }
    }

    private void beaconTrace(WorkstationActionRequest request, String message) {
        if (!isBeaconTraceRequest(request)) {
            return;
        }
        plugin.getLogger().info("ServerMesh beacon trace seq="
                + request.sequence()
                + " action=" + request.action()
                + " reason=" + request.reason()
                + " pos=" + request.blockX() + "," + request.blockY() + "," + request.blockZ()
                + " blockType=" + request.blockType()
                + " selected=" + request.selectedRecipeKey()
                + " data=" + request.actionData()
                + " items=" + describeRequestItems(request.items())
                + " :: " + message);
    }

    private String describeRequestItems(List<BlockEntityItemSnapshot> items) {
        if (items == null || items.isEmpty()) {
            return "[]";
        }
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            BlockEntityItemSnapshot item = items.get(i);
            if (i > 0) {
                builder.append(", ");
            }
            if (item == null) {
                builder.append("null");
            } else {
                builder.append("slot=").append(item.slot())
                        .append(' ').append(item.item()).append('x').append(item.amount());
                if (item.itemData() != null) {
                    builder.append(" data=").append(item.itemData());
                }
            }
        }
        return builder.append(']').toString();
    }

    private String describePaperStack(ItemStack stack) {
        if (!isUsableInput(stack)) {
            return "empty";
        }
        return stack.getType().getKey() + "x" + stack.getAmount();
    }

    private WorkstationActionResponse beaconTraceResponse(WorkstationActionRequest request, WorkstationActionResponse response, String stage) {
        if (isBeaconTraceRequest(request)) {
            WorkstationSnapshot snapshot = response == null ? null : response.snapshot();
            plugin.getLogger().info("ServerMesh beacon trace seq="
                    + request.sequence()
                    + " response stage=" + stage
                    + " ok=" + (response == null ? null : response.ok())
                    + " message=" + (response == null ? null : response.message())
                    + " guiData=" + (snapshot == null ? null : snapshot.guiData())
                    + " snapshotItems=" + (snapshot == null ? null : describeRequestItems(snapshot.items()))
                    + " taken=" + (response == null ? null : response.takenItem()));
        }
        return response;
    }


    public WorkstationActionResponse workstationAction(WorkstationActionRequest request) {
        if (request == null || request.playerId() == null) {
            return WorkstationActionResponse.fail("missing workstation request/player id", null);
        }
        beaconTrace(request, "received by Paper adapter");
        if (!config().ownsBlockStrict(request.blockX(), request.blockZ())) {
            return beaconTraceResponse(request, WorkstationActionResponse.fail("workstation is outside Paper shard authority bounds: "
                    + request.blockX() + "," + request.blockZ(), null), "outside-authority");
        }
        World world = world();
        int chunkX = Math.floorDiv(request.blockX(), 16);
        int chunkZ = Math.floorDiv(request.blockZ(), 16);
        chunkToucher.touch(chunkX, chunkZ, "workstation-action");
        if (config().loadChunksOnDemand) {
            world.loadChunk(chunkX, chunkZ, true);
        }
        org.bukkit.block.Block block = world.getBlockAt(request.blockX(), request.blockY(), request.blockZ());
        String actualType = block.getType().getKey().toString();
        String requestedType = request.blockType() == null ? actualType : request.blockType();
        beaconTrace(request, "resolved block actualType=" + actualType + " requestedType=" + requestedType
                + " loadedChunk=" + block.getChunk().isLoaded());
        if (!isWorkstationMaterial(block.getType())) {
            return beaconTraceResponse(request, WorkstationActionResponse.fail("block is not a supported ServerMesh workstation: " + actualType, null), "unsupported-material");
        }
        if (!actualType.equals(requestedType)) {
            requestedType = actualType;
        }

        int inventorySize = workstationInventorySize(requestedType);
        if (inventorySize <= 0) {
            return beaconTraceResponse(request, WorkstationActionResponse.fail("unsupported workstation type: " + requestedType, null), "unsupported-type");
        }
        ItemStack[] contents = workstationContentsFromRequest(request.items(), inventorySize);
        if (isBeaconTraceRequest(request)) {
            plugin.getLogger().info("ServerMesh beacon trace seq=" + request.sequence()
                    + " computed request contents[0]=" + (contents.length > 0 ? describePaperStack(contents[0]) : "missing"));
        }
        WorkstationComputation computation = computeWorkstation(world, block, request.playerId(), requestedType, contents,
                request.selectedRecipeKey(), request.actionData(), request.action());
        WorkstationSnapshot snapshot = workstationSnapshot(
                block,
                requestedType,
                inventorySize,
                computation.contents(),
                computation.previewResult(),
                computation.selectedRecipeKey(),
                computation.recipeOptions(),
                computation.guiData());
        if (!computation.ok()) {
            return beaconTraceResponse(request, WorkstationActionResponse.fail(computation.message(), snapshot), "computation-failed");
        }
        BlockEntityItemSnapshot taken = PaperItemStackCodec.itemSnapshotForStack(workstationResultSlot(requestedType), computation.takenResult(), null);
        WorkstationActionResponse response = taken == null ? WorkstationActionResponse.ok(snapshot) : WorkstationActionResponse.ok(snapshot, taken);
        return beaconTraceResponse(request, response, "ok");
    }

    private WorkstationComputation computeWorkstation(World world,
                                                       org.bukkit.block.Block block,
                                                       UUID playerId,
                                                       String type,
                                                       ItemStack[] contents,
                                                       String selectedRecipeKey,
                                                       String actionData,
                                                       String action) {
        String normalized = type == null ? "" : type.toLowerCase(Locale.ROOT);
        boolean takeResult = WorkstationActionRequest.ACTION_TAKE_RESULT.equals(action);
        boolean beaconConfirm = WorkstationActionRequest.ACTION_BEACON_CONFIRM.equals(action);
        return switch (normalized) {
            case "minecraft:crafting_table" -> computeCraftingWorkstation(world, contents, takeResult);
            case "minecraft:stonecutter" -> computeStonecutterWorkstation(contents, selectedRecipeKey, takeResult);
            case "minecraft:smithing_table" -> computeSmithingWorkstation(contents, takeResult);
            case "minecraft:cartography_table" -> computeCartographyWorkstation(contents, takeResult);
            case "minecraft:grindstone" -> computeGrindstoneWorkstation(contents, takeResult);
            case "minecraft:beacon" -> computeBeaconWorkstation(block, contents, actionData, beaconConfirm);
            case "minecraft:enchanting_table" -> computeEnchantingWorkstation(world, block, playerId, contents, actionData, selectedRecipeKey, takeResult);
            case "minecraft:anvil", "minecraft:chipped_anvil", "minecraft:damaged_anvil" -> computeAnvilWorkstation(contents, actionData, takeResult);
            case "minecraft:loom" -> computeLoomWorkstation(contents, actionData, selectedRecipeKey, takeResult);
            default -> WorkstationComputation.fail(contents, null, null, selectedRecipeKey, "unsupported workstation type: " + type);
        };
    }

    private ItemStack[] copyCraftingMatrix(ItemStack[] source) {
        ItemStack[] copy = new ItemStack[9];
        if (source == null) {
            return copy;
        }
        for (int i = 0; i < Math.min(copy.length, source.length); i++) {
            copy[i] = cloneOrNull(source[i]);
        }
        return copy;
    }

    private WorkstationComputation computeCraftingWorkstation(World world, ItemStack[] contents, boolean takeResult) {
        ItemStack[] matrix = new ItemStack[9];
        for (int i = 0; i < 9; i++) {
            matrix[i] = cloneOrNull(contents[1 + i]);
        }
        ItemCraftResult craftResult;
        try {
            craftResult = Bukkit.craftItemResult(copyCraftingMatrix(matrix), world);
        } catch (Throwable e) {
            return WorkstationComputation.fail(contents, null, null, null, "crafting lookup failed: " + e.getMessage());
        }
        ItemStack result = craftResult == null ? null : craftResult.getResult();
        if (!isUsableResult(result)) {
            return WorkstationComputation.ok(contents, null, null, null);
        }
        if (!takeResult) {
            return WorkstationComputation.ok(contents, result.clone(), null, null);
        }
        ItemStack[] after = cloneContents(contents);
        ItemStack[] resultingMatrix = craftingResultingMatrix(craftResult);
        if (resultingMatrix != null && resultingMatrix.length == 9) {
            for (int i = 0; i < 9; i++) {
                after[1 + i] = cloneOrNull(resultingMatrix[i]);
            }
        } else {
            for (int i = 1; i <= 9; i++) {
                after[i] = decrementPaperStack(after[i], 1);
            }
        }
        ItemStack next = null;
        try {
            ItemCraftResult nextResult = Bukkit.craftItemResult(craftingMatrixFromContents(after), world);
            next = nextResult == null ? null : nextResult.getResult();
        } catch (Throwable ignored) {
        }
        return WorkstationComputation.ok(after, isUsableResult(next) ? next.clone() : null, result.clone(), null);
    }


    private ItemStack[] craftingResultingMatrix(ItemCraftResult craftResult) {
        if (craftResult == null) {
            return null;
        }
        try {
            Object value = craftResult.getClass().getMethod("getResultingMatrix").invoke(craftResult);
            if (value instanceof ItemStack[] matrix) {
                return matrix;
            }
        } catch (Throwable ignored) {
            // Older/forked Paper builds expose only the resulting item. The caller falls back to
            // consuming one item from each non-empty input slot, which is conservative and avoids
            // inventing container state the shard did not confirm.
        }
        return null;
    }

    private WorkstationComputation computeStonecutterWorkstation(ItemStack[] contents, String selectedRecipeKey, boolean takeResult) {
        ItemStack input = contents.length > 0 ? contents[0] : null;
        if (!isUsableInput(input)) {
            return WorkstationComputation.ok(contents, null, null, null, List.of());
        }
        List<StonecuttingRecipe> recipes = stonecuttingRecipesFor(input);
        List<WorkstationRecipeOption> options = stonecutterRecipeOptions(input, recipes);
        if (recipes.isEmpty()) {
            return WorkstationComputation.ok(contents, null, null, null, options);
        }
        StonecuttingRecipe recipe = selectedStonecuttingRecipe(recipes, selectedRecipeKey);
        if (recipe == null) {
            recipe = recipes.get(0);
        }
        ItemStack result = recipe.getResult();
        String key = recipe.getKey().toString();
        if (!isUsableResult(result)) {
            return WorkstationComputation.ok(contents, null, null, key, options);
        }
        if (!takeResult) {
            return WorkstationComputation.ok(contents, result.clone(), null, key, options);
        }
        ItemStack[] after = cloneContents(contents);
        after[0] = decrementPaperStack(after[0], 1);
        ItemStack next = isUsableInput(after[0]) && recipe.getInputChoice().test(after[0]) ? result.clone() : null;
        List<StonecuttingRecipe> nextRecipes = isUsableInput(after[0]) ? stonecuttingRecipesFor(after[0]) : List.of();
        List<WorkstationRecipeOption> nextOptions = isUsableInput(after[0]) ? stonecutterRecipeOptions(after[0], nextRecipes) : List.of();
        String nextSelectedKey = next == null ? null : key;
        return WorkstationComputation.ok(after, next, result.clone(), nextSelectedKey, nextOptions);
    }

    private List<StonecuttingRecipe> stonecuttingRecipesFor(ItemStack input) {
        if (!isUsableInput(input)) {
            return List.of();
        }
        List<StonecuttingRecipe> recipes = new ArrayList<>();
        Iterator<Recipe> iterator = Bukkit.recipeIterator();
        while (iterator.hasNext()) {
            Recipe recipe = iterator.next();
            if (recipe instanceof StonecuttingRecipe stonecuttingRecipe && stonecuttingRecipe.getInputChoice().test(input)) {
                recipes.add(stonecuttingRecipe);
            }
        }
        recipes.sort(Comparator.comparing(recipe -> recipe.getKey().toString()));
        return recipes;
    }

    private List<WorkstationRecipeOption> stonecutterRecipeOptions(ItemStack input, List<StonecuttingRecipe> recipes) {
        if (!isUsableInput(input) || recipes == null || recipes.isEmpty()) {
            return List.of();
        }
        List<WorkstationRecipeOption> options = new ArrayList<>();
        BlockEntityItemSnapshot inputSnapshot = PaperItemStackCodec.itemSnapshotForStack(0, singlePaperStack(input), null);
        int index = 0;
        for (StonecuttingRecipe recipe : recipes) {
            if (recipe == null || !isUsableResult(recipe.getResult())) {
                continue;
            }
            BlockEntityItemSnapshot resultSnapshot = PaperItemStackCodec.itemSnapshotForStack(1, recipe.getResult(), null);
            if (resultSnapshot == null) {
                continue;
            }
            options.add(new WorkstationRecipeOption(index++, recipe.getKey().toString(), inputSnapshot, resultSnapshot));
        }
        return options;
    }

    private StonecuttingRecipe selectedStonecuttingRecipe(List<StonecuttingRecipe> recipes, String selectedRecipeKey) {
        if (recipes == null || recipes.isEmpty()) {
            return null;
        }
        if (selectedRecipeKey == null || selectedRecipeKey.isBlank()) {
            return recipes.get(0);
        }
        for (StonecuttingRecipe recipe : recipes) {
            if (recipe != null && selectedRecipeKey.equals(recipe.getKey().toString())) {
                return recipe;
            }
        }
        return recipes.get(0);
    }

    private ItemStack singlePaperStack(ItemStack stack) {
        if (!isUsableInput(stack)) {
            return null;
        }
        ItemStack copy = stack.clone();
        copy.setAmount(1);
        return copy;
    }

    private WorkstationComputation computeSmithingWorkstation(ItemStack[] contents, boolean takeResult) {
        ItemStack template = contents.length > 0 ? contents[0] : null;
        ItemStack base = contents.length > 1 ? contents[1] : null;
        ItemStack addition = contents.length > 2 ? contents[2] : null;
        if (!isUsableInput(base)) {
            return WorkstationComputation.ok(contents, null, null, null);
        }
        SmithingRecipe recipe = findSmithingRecipe(template, base, addition);
        ItemStack result = smithingResultForRecipe(recipe, template, base, addition);
        if (recipe == null || !isUsableResult(result)) {
            return WorkstationComputation.ok(contents, null, null, null);
        }
        String key = recipe.getKey().toString();
        if (!takeResult) {
            return WorkstationComputation.ok(contents, result.clone(), null, key);
        }
        ItemStack[] after = cloneContents(contents);
        after[0] = decrementPaperStack(after[0], 1);
        after[1] = decrementPaperStack(after[1], 1);
        after[2] = decrementPaperStack(after[2], 1);
        SmithingRecipe nextRecipe = findSmithingRecipe(after[0], after[1], after[2]);
        ItemStack next = smithingResultForRecipe(nextRecipe, after[0], after[1], after[2]);
        return WorkstationComputation.ok(after, isUsableResult(next) ? next.clone() : null, result.clone(), key);
    }

    private WorkstationComputation computeCartographyWorkstation(ItemStack[] contents, boolean takeResult) {
        ItemStack map = contents.length > 0 ? contents[0] : null;
        ItemStack addition = contents.length > 1 ? contents[1] : null;
        if (!isUsableInput(map) || map.getType() != Material.FILLED_MAP || !isUsableInput(addition)) {
            return WorkstationComputation.ok(contents, null, null, null);
        }
        ItemStack result = null;
        if (addition.getType() == Material.MAP) {
            result = map.clone();
            result.setAmount(2);
        } else if (addition.getType() == Material.PAPER || addition.getType() == Material.GLASS_PANE) {
            result = map.clone();
            result.setAmount(1);
        }
        if (!isUsableResult(result)) {
            return WorkstationComputation.ok(contents, null, null, null);
        }
        if (!takeResult) {
            return WorkstationComputation.ok(contents, result, null, null);
        }
        ItemStack[] after = cloneContents(contents);
        after[0] = decrementPaperStack(after[0], 1);
        after[1] = decrementPaperStack(after[1], 1);
        return WorkstationComputation.ok(after, null, result, null);
    }

    private WorkstationComputation computeGrindstoneWorkstation(ItemStack[] contents, boolean takeResult) {
        ItemStack first = contents.length > 0 ? contents[0] : null;
        ItemStack second = contents.length > 1 ? contents[1] : null;
        ItemStack result = grindstoneResult(first, second);
        if (!isUsableResult(result)) {
            return WorkstationComputation.ok(contents, null, null, null);
        }
        if (!takeResult) {
            return WorkstationComputation.ok(contents, result, null, null);
        }
        ItemStack[] after = cloneContents(contents);
        after[0] = null;
        after[1] = null;
        return WorkstationComputation.ok(after, null, result, null);
    }

    private ItemStack grindstoneResult(ItemStack first, ItemStack second) {
        ItemStack source = isUsableInput(first) ? first : second;
        if (!isUsableInput(source)) {
            return null;
        }
        if (isUsableInput(first) && isUsableInput(second) && first.getType() != second.getType()) {
            return null;
        }
        ItemStack result = source.clone();
        result.setAmount(1);
        for (org.bukkit.enchantments.Enchantment enchantment : new ArrayList<>(result.getEnchantments().keySet())) {
            result.removeEnchantment(enchantment);
        }
        ItemMeta meta = result.getItemMeta();
        if (meta instanceof org.bukkit.inventory.meta.Damageable damageable) {
            damageable.setDamage(0);
            result.setItemMeta(meta);
        }
        return result;
    }


    private WorkstationComputation computeBeaconWorkstation(org.bukkit.block.Block block, ItemStack[] contents, String actionData, boolean confirm) {
        ItemStack payment = contents.length > 0 ? contents[0] : null;
        ItemStack[] after = cloneContents(contents);
        Beacon beacon = block != null && block.getState() instanceof Beacon b ? b : null;
        int tier = beacon == null ? 0 : Math.max(0, beacon.getTier());

        BeaconSelectionState storedSelection = beaconSelectionState(block, beacon);
        PotionEffectType currentPrimary = storedSelection.primary();
        PotionEffectType currentSecondary = storedSelection.secondary();

        String requestedPrimaryKey = WorkstationDataCodec.get(actionData, "primary");
        String requestedSecondaryKey = WorkstationDataCodec.get(actionData, "secondary");
        PotionEffectType requestedPrimary = potionEffectByKey(requestedPrimaryKey);
        PotionEffectType requestedSecondary = potionEffectByKey(requestedSecondaryKey);

        beaconDebugInfo("ServerMesh beacon trace compute confirm=" + confirm
                + " pos=" + (block == null ? "null" : block.getX() + "," + block.getY() + "," + block.getZ())
                + " payment=" + describePaperStack(payment)
                + " tier=" + tier
                + " actionData=" + actionData
                + " requestedPrimaryKey=" + requestedPrimaryKey
                + " requestedPrimary=" + (requestedPrimary == null ? null : vanillaBeaconEffectKey(requestedPrimary))
                + " requestedSecondaryKey=" + requestedSecondaryKey
                + " requestedSecondary=" + (requestedSecondary == null ? null : vanillaBeaconEffectKey(requestedSecondary))
                + " currentPrimary=" + (currentPrimary == null ? null : vanillaBeaconEffectKey(currentPrimary))
                + " currentSecondary=" + (currentSecondary == null ? null : vanillaBeaconEffectKey(currentSecondary)));

        PotionEffectType displayPrimary = requestedPrimary != null && isValidBeaconPrimary(requestedPrimary, tier)
                ? requestedPrimary
                : currentPrimary;
        PotionEffectType displaySecondary = requestedSecondary != null && isValidBeaconSecondary(displayPrimary, requestedSecondary, tier)
                ? requestedSecondary
                : currentSecondary;
        String guiData = beaconGuiData(tier, displayPrimary, displaySecondary);

        if (!confirm) {
            beaconDebugInfo("ServerMesh beacon trace compute evaluate guiData=" + guiData);
            return WorkstationComputation.ok(after, null, null, null, List.of(), guiData);
        }

        // Beacon confirmation is an atomic menu action: selected effect + valid payment.
        // Never consume the payment unless the selected effect was explicitly carried in
        // this request and validated for the current beacon tier.
        if (beacon == null) {
            beaconDebugWarning("ServerMesh beacon trace reject: block is not a beacon");
            return WorkstationComputation.fail(contents, null, null, null, "block is not a beacon", List.of(), guiData);
        }
        if (tier <= 0) {
            beaconDebugWarning("ServerMesh beacon trace reject: beacon has no valid pyramid tier");
            return WorkstationComputation.fail(contents, null, null, null, "beacon has no valid pyramid tier", List.of(), guiData);
        }
        if (!isUsableInput(payment)) {
            beaconDebugWarning("ServerMesh beacon trace reject: missing beacon payment");
            return WorkstationComputation.fail(contents, null, null, null, "missing beacon payment", List.of(), guiData);
        }
        if (!isBeaconPayment(payment)) {
            beaconDebugWarning("ServerMesh beacon trace reject: invalid beacon payment item " + describePaperStack(payment));
            return WorkstationComputation.fail(contents, null, null, null, "invalid beacon payment item", List.of(), guiData);
        }
        if (requestedPrimaryKey == null || requestedPrimaryKey.isBlank() || requestedPrimary == null) {
            beaconDebugWarning("ServerMesh beacon trace reject: missing beacon primary effect requestedPrimaryKey=" + requestedPrimaryKey);
            return WorkstationComputation.fail(contents, null, null, null, "missing beacon primary effect", List.of(), guiData);
        }
        if (!isValidBeaconPrimary(requestedPrimary, tier)) {
            beaconDebugWarning("ServerMesh beacon trace reject: invalid primary effect " + vanillaBeaconEffectKey(requestedPrimary) + " tier=" + tier);
            return WorkstationComputation.fail(contents, null, null, null, "invalid beacon primary effect", List.of(), guiData);
        }
        if (requestedSecondary != null && !isValidBeaconSecondary(requestedPrimary, requestedSecondary, tier)) {
            beaconDebugWarning("ServerMesh beacon trace reject: invalid secondary effect " + vanillaBeaconEffectKey(requestedSecondary) + " tier=" + tier);
            return WorkstationComputation.fail(contents, null, null, null, "invalid beacon secondary effect", List.of(), guiData);
        }

        try {
            beaconDebugInfo("ServerMesh beacon trace persisting primary=" + vanillaBeaconEffectKey(requestedPrimary)
                    + " secondary=" + (requestedSecondary == null ? null : vanillaBeaconEffectKey(requestedSecondary)));
            boolean persisted = persistBeaconSelection(block, beacon, requestedPrimary, requestedSecondary);
            beaconDebugInfo("ServerMesh beacon trace persist result=" + persisted);
            if (!persisted) {
                return WorkstationComputation.fail(contents, null, null, null,
                        "beacon selection did not persist to block entity", List.of(), guiData);
            }

            // Store the same committed state in the mesh cache after the vanilla block
            // entity has been written. The cache is only a display/session helper; the
            // block entity is the authoritative Paper-side beacon state.
            storeBeaconSelection(block, requestedPrimary, requestedSecondary);
            after[0] = decrementPaperStack(after[0], 1);
            guiData = beaconGuiData(tier, requestedPrimary, requestedSecondary);
            guiData = WorkstationDataCodec.putInt(guiData, "beacon_committed", 1);
            guiData = WorkstationDataCodec.putInt(guiData, "beacon_payment_consumed", 1);
            beaconDebugInfo("ServerMesh beacon trace payment consumed after persistence after[0]=" + describePaperStack(after[0])
                    + " guiData=" + guiData);
        } catch (Throwable e) {
            beaconDebugWarning("ServerMesh beacon trace exception during update: " + e);
            return WorkstationComputation.fail(contents, null, null, null, "beacon update failed: " + e.getMessage(), List.of(), guiData);
        }
        return WorkstationComputation.ok(after, null, null, null, List.of(), guiData);
    }

    private WorkstationComputation computeEnchantingWorkstation(World world,
                                                                org.bukkit.block.Block block,
                                                                UUID playerId,
                                                                ItemStack[] contents,
                                                                String actionData,
                                                                String selectedRecipeKey,
                                                                boolean takeResult) {
        ItemStack item = contents.length > 0 ? contents[0] : null;
        ItemStack lapis = contents.length > 1 ? contents[1] : null;
        int power = enchantingPower(world, block);
        int seed = enchantSeed(playerId, block, item);
        int[] costs = enchantmentCosts(item, lapis, power, seed);
        EnchantmentOffer[] offers = enchantmentOffers(item, costs, seed);
        String guiData = enchantGuiData(seed, costs, offers);
        if (!takeResult) {
            return WorkstationComputation.ok(contents, null, null, selectedRecipeKey, List.of(), guiData);
        }
        int button = WorkstationDataCodec.getInt(actionData, "button", selectedRecipeKey != null && selectedRecipeKey.startsWith("enchant:") ? safeParseInt(selectedRecipeKey.substring("enchant:".length()), -1) : -1);
        if (button < 0 || button >= 3 || costs[button] <= 0 || !isUsableInput(item) || offers[button] == null) {
            return WorkstationComputation.ok(contents, null, null, selectedRecipeKey, List.of(), guiData);
        }
        int lapisCost = button + 1;
        boolean gatewayCreative = isGatewayCreative(actionData);
        if (!gatewayCreative && (!isUsableInput(lapis) || lapis.getType() != Material.LAPIS_LAZULI || lapis.getAmount() < lapisCost)) {
            return WorkstationComputation.fail(contents, null, null, selectedRecipeKey, "not enough lapis lazuli", List.of(), guiData);
        }
        ItemStack enchanted = enchantTableResult(item, offers[button]);
        if (!isUsableResult(enchanted)) {
            return WorkstationComputation.ok(contents, null, null, selectedRecipeKey, List.of(), guiData);
        }
        ItemStack[] after = cloneContents(contents);
        after[0] = enchanted;
        if (!gatewayCreative) {
            after[1] = decrementPaperStack(after[1], lapisCost);
        }
        int[] nextCosts = enchantmentCosts(after[0], after[1], power, seed + 31);
        EnchantmentOffer[] nextOffers = enchantmentOffers(after[0], nextCosts, seed + 31);
        return WorkstationComputation.ok(after, null, null, selectedRecipeKey, List.of(), enchantGuiData(seed + 31, nextCosts, nextOffers));
    }

    private WorkstationComputation computeAnvilWorkstation(ItemStack[] contents, String actionData, boolean takeResult) {
        String rename = WorkstationDataCodec.get(actionData, "rename");
        AnvilComputation result = anvilResult(contents.length > 0 ? contents[0] : null, contents.length > 1 ? contents[1] : null, rename);
        String guiData = WorkstationDataCodec.putInt(null, "anvil_cost", result.cost());
        if (!isUsableResult(result.result())) {
            return WorkstationComputation.ok(contents, null, null, null, List.of(), guiData);
        }
        if (!takeResult) {
            return WorkstationComputation.ok(contents, result.result(), null, null, List.of(), guiData);
        }
        ItemStack[] after = cloneContents(contents);
        after[0] = decrementPaperStack(after[0], 1);
        if (isUsableInput(after.length > 1 ? after[1] : null)) {
            after[1] = decrementPaperStack(after[1], 1);
        }
        AnvilComputation next = anvilResult(after.length > 0 ? after[0] : null, after.length > 1 ? after[1] : null, rename);
        return WorkstationComputation.ok(after, isUsableResult(next.result()) ? next.result() : null, result.result(), null,
                List.of(), WorkstationDataCodec.putInt(null, "anvil_cost", next.cost()));
    }

    private WorkstationComputation computeLoomWorkstation(ItemStack[] contents, String actionData, String selectedRecipeKey, boolean takeResult) {
        ItemStack banner = contents.length > 0 ? contents[0] : null;
        ItemStack dye = contents.length > 1 ? contents[1] : null;
        ItemStack patternItem = contents.length > 2 ? contents[2] : null;
        List<PatternType> patterns = loomPatterns(patternItem);
        List<WorkstationRecipeOption> options = loomRecipeOptions(banner, dye, patternItem, patterns);
        int selected = WorkstationDataCodec.getInt(actionData, "button", selectedRecipeKey != null && selectedRecipeKey.startsWith("loom:") ? safeParseInt(selectedRecipeKey.substring("loom:".length()), -1) : -1);
        if (selected < 0 && !patterns.isEmpty()) {
            selected = 0;
        }
        if (selected >= patterns.size()) {
            selected = -1;
        }
        String guiData = WorkstationDataCodec.putInt(null, "loom_selected", selected);
        ItemStack result = selected >= 0 ? loomResult(banner, dye, patterns.get(selected)) : null;
        String key = selected >= 0 ? "loom:" + selected : null;
        if (!isUsableResult(result)) {
            return WorkstationComputation.ok(contents, null, null, key, options, guiData);
        }
        if (!takeResult) {
            return WorkstationComputation.ok(contents, result, null, key, options, guiData);
        }
        ItemStack[] after = cloneContents(contents);
        after[0] = decrementPaperStack(after[0], 1);
        after[1] = decrementPaperStack(after[1], 1);
        List<PatternType> nextPatterns = loomPatterns(after.length > 2 ? after[2] : null);
        ItemStack next = selected >= 0 && selected < nextPatterns.size() ? loomResult(after[0], after[1], nextPatterns.get(selected)) : null;
        return WorkstationComputation.ok(after, isUsableResult(next) ? next : null, result, key,
                loomRecipeOptions(after.length > 0 ? after[0] : null, after.length > 1 ? after[1] : null, after.length > 2 ? after[2] : null, nextPatterns), guiData);
    }

    private BeaconSelectionState beaconSelectionState(org.bukkit.block.Block block, Beacon beacon) {
        if (block != null) {
            BeaconSelectionState stored = beaconSelections.get(positionKey(block.getX(), block.getY(), block.getZ()));
            if (stored != null) {
                return stored;
            }
        }
        PotionEffectType primary = beacon == null || beacon.getPrimaryEffect() == null ? null : beacon.getPrimaryEffect().getType();
        PotionEffectType secondary = beacon == null || beacon.getSecondaryEffect() == null ? null : beacon.getSecondaryEffect().getType();
        return new BeaconSelectionState(primary, secondary);
    }

    private void storeBeaconSelection(org.bukkit.block.Block block, PotionEffectType primary, PotionEffectType secondary) {
        if (block == null) {
            return;
        }
        long key = positionKey(block.getX(), block.getY(), block.getZ());
        if (primary == null && secondary == null) {
            beaconSelections.remove(key);
        } else {
            beaconSelections.put(key, new BeaconSelectionState(primary, secondary));
        }
    }

    private boolean persistBeaconSelection(org.bukkit.block.Block block, Beacon beacon, PotionEffectType primary, PotionEffectType secondary) {
        if (block == null || beacon == null || primary == null) {
            return false;
        }

        String primaryKey = vanillaBeaconEffectKey(primary);
        String secondaryKey = secondary == null ? null : vanillaBeaconEffectKey(secondary);
        beaconDebugInfo("ServerMesh beacon confirm at " + block.getWorld().getName()
                + " " + block.getX() + "," + block.getY() + "," + block.getZ()
                + " primary=" + primaryKey
                + (secondaryKey == null || secondaryKey.isBlank() ? "" : " secondary=" + secondaryKey));

        // Apply Bukkit's beacon BlockState API first as a harmless side effect. Do
        // not trust it as persistence proof: testing showed it can leave /data get
        // block without primary_effect.
        try {
            beacon.setPrimaryEffect(primary);
            beacon.setSecondaryEffect(secondary);
            beacon.update(true, true);
        } catch (Throwable e) {
            plugin.getLogger().warning("ServerMesh beacon Bukkit side-effect update failed at "
                    + block.getX() + "," + block.getY() + "," + block.getZ() + ": " + e.getMessage());
        }

        // Prefer a direct NMS block-entity write. The vanilla /data command path is
        // still kept as a fallback because it was the first persistence path proven
        // by manual testing, but commands can print unavoidable Minecraft feedback
        // to the Paper console on some builds. Direct writes avoid that console spam.
        if (writeBeaconSelectionNms(block, primary, secondary)) {
            return true;
        }

        boolean dataPersisted = writeBeaconSelectionData(block, primary, secondary);
        if (!dataPersisted) {
            plugin.getLogger().warning("ServerMesh beacon persistence failed at "
                    + block.getWorld().getName() + " " + block.getX() + "," + block.getY() + "," + block.getZ()
                    + " primary=" + primaryKey + "; refusing to consume payment.");
            return false;
        }

        beaconDebugInfo("ServerMesh beacon fallback data command persisted at " + block.getWorld().getName()
                + " " + block.getX() + "," + block.getY() + "," + block.getZ()
                + " primary=" + primaryKey
                + (secondaryKey == null || secondaryKey.isBlank() ? "" : " secondary=" + secondaryKey));
        return true;
    }

    private boolean writeBeaconSelectionNms(org.bukkit.block.Block block, PotionEffectType primary, PotionEffectType secondary) {
        if (block == null || primary == null) {
            return false;
        }
        try {
            Object level = invokeNoArg(block.getWorld(), "getHandle");
            if (level == null) {
                beaconDebugInfo("ServerMesh beacon NMS persistence unavailable: CraftWorld#getHandle unavailable");
                return false;
            }
            Object pos = nmsBlockPos(block.getX(), block.getY(), block.getZ());
            if (pos == null) {
                beaconDebugInfo("ServerMesh beacon NMS persistence unavailable: BlockPos constructor unavailable");
                return false;
            }
            Object tile = invokeMethod(level, "getBlockEntity", pos);
            if (tile == null) {
                beaconDebugInfo("ServerMesh beacon NMS persistence unavailable: no block entity at "
                        + block.getX() + "," + block.getY() + "," + block.getZ());
                return false;
            }
            String tileName = tile.getClass().getName().toLowerCase(Locale.ROOT);
            if (!tileName.contains("beacon")) {
                beaconDebugInfo("ServerMesh beacon NMS persistence unavailable: block entity is " + tile.getClass().getName());
                return false;
            }

            Object primaryHandle = nmsEffectHandle(primary);
            Object secondaryHandle = secondary == null ? null : nmsEffectHandle(secondary);
            if (primaryHandle == null) {
                beaconDebugInfo("ServerMesh beacon NMS persistence unavailable: could not resolve NMS effect for "
                        + vanillaBeaconEffectKey(primary));
                return false;
            }

            boolean primarySet = setNmsBeaconEffect(tile, "primary", primaryHandle);
            boolean secondarySet = secondary == null
                    ? clearNmsBeaconEffect(tile, "secondary")
                    : setNmsBeaconEffect(tile, "secondary", secondaryHandle);
            if (!primarySet || !secondarySet) {
                beaconDebugInfo("ServerMesh beacon NMS persistence unavailable: primarySet=" + primarySet
                        + " secondarySet=" + secondarySet
                        + " tile=" + tile.getClass().getName());
                return false;
            }

            markNmsBlockEntityChanged(level, pos, tile);
            beaconDebugInfo("ServerMesh beacon NMS persisted at " + block.getWorld().getName()
                    + " " + block.getX() + "," + block.getY() + "," + block.getZ()
                    + " primary=" + vanillaBeaconEffectKey(primary)
                    + (secondary == null ? "" : " secondary=" + vanillaBeaconEffectKey(secondary)));
            return true;
        } catch (Throwable e) {
            beaconDebugInfo("ServerMesh beacon NMS persistence unavailable at "
                    + block.getX() + "," + block.getY() + "," + block.getZ() + ": "
                    + e.getClass().getSimpleName() + ": " + e.getMessage());
            return false;
        }
    }

    private Object nmsBlockPos(int x, int y, int z) {
        try {
            Class<?> blockPos = Class.forName("net.minecraft.core.BlockPos");
            try {
                return blockPos.getConstructor(int.class, int.class, int.class).newInstance(x, y, z);
            } catch (NoSuchMethodException ignored) {
                for (java.lang.reflect.Method method : blockPos.getMethods()) {
                    if (java.lang.reflect.Modifier.isStatic(method.getModifiers())
                            && method.getParameterCount() == 3
                            && method.getParameterTypes()[0] == double.class
                            && method.getParameterTypes()[1] == double.class
                            && method.getParameterTypes()[2] == double.class
                            && blockPos.isAssignableFrom(method.getReturnType())) {
                        return method.invoke(null, (double) x, (double) y, (double) z);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private Object nmsEffectHandle(PotionEffectType type) {
        if (type == null) {
            return null;
        }
        List<Object> candidates = new ArrayList<>();
        collectNmsEffectCandidate(candidates, type);
        for (String methodName : List.of("getHandle", "getHandleHolder", "getKey")) {
            collectNmsEffectCandidate(candidates, invokeNoArg(type, methodName));
        }
        for (java.lang.reflect.Method method : type.getClass().getMethods()) {
            if (method.getParameterCount() != 0) {
                continue;
            }
            String name = method.getName().toLowerCase(Locale.ROOT);
            if (!name.contains("handle") && !name.contains("holder")) {
                continue;
            }
            try {
                collectNmsEffectCandidate(candidates, method.invoke(type));
            } catch (Throwable ignored) {
            }
        }
        for (Object candidate : candidates) {
            if (candidate != null && candidate.getClass().getName().startsWith("net.minecraft")) {
                return candidate;
            }
        }
        return null;
    }

    private void collectNmsEffectCandidate(List<Object> candidates, Object value) {
        if (value == null || candidates.contains(value)) {
            return;
        }
        candidates.add(value);
        for (String methodName : List.of("builtInRegistryHolder", "value")) {
            try {
                Object next = value.getClass().getMethod(methodName).invoke(value);
                if (next != null && !candidates.contains(next)) {
                    candidates.add(next);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private boolean setNmsBeaconEffect(Object tile, String role, Object effectHandle) {
        if (tile == null || effectHandle == null) {
            return false;
        }
        String roleLower = role.toLowerCase(Locale.ROOT);
        for (java.lang.reflect.Method method : allMethods(tile.getClass())) {
            String name = method.getName().toLowerCase(Locale.ROOT);
            if (method.getParameterCount() != 1 || !name.contains(roleLower)) {
                continue;
            }
            if (tryInvokeEffectSetter(tile, method, effectHandle)) {
                return true;
            }
        }
        for (java.lang.reflect.Field field : allFields(tile.getClass())) {
            String name = field.getName().toLowerCase(Locale.ROOT);
            if (!name.contains(roleLower)) {
                continue;
            }
            if (trySetEffectField(tile, field, effectHandle)) {
                return true;
            }
        }
        return false;
    }

    private boolean clearNmsBeaconEffect(Object tile, String role) {
        if (tile == null) {
            return false;
        }
        String roleLower = role.toLowerCase(Locale.ROOT);
        for (java.lang.reflect.Method method : allMethods(tile.getClass())) {
            String name = method.getName().toLowerCase(Locale.ROOT);
            if (method.getParameterCount() != 1 || !name.contains(roleLower)) {
                continue;
            }
            Class<?> parameter = method.getParameterTypes()[0];
            try {
                method.setAccessible(true);
                if (java.util.Optional.class.isAssignableFrom(parameter)) {
                    method.invoke(tile, java.util.Optional.empty());
                    return true;
                }
                method.invoke(tile, new Object[]{null});
                return true;
            } catch (Throwable ignored) {
            }
        }
        for (java.lang.reflect.Field field : allFields(tile.getClass())) {
            String name = field.getName().toLowerCase(Locale.ROOT);
            if (!name.contains(roleLower)) {
                continue;
            }
            try {
                field.setAccessible(true);
                if (java.util.Optional.class.isAssignableFrom(field.getType())) {
                    field.set(tile, java.util.Optional.empty());
                } else {
                    field.set(tile, null);
                }
                return true;
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    private boolean tryInvokeEffectSetter(Object tile, java.lang.reflect.Method method, Object effectHandle) {
        try {
            method.setAccessible(true);
            Class<?> parameter = method.getParameterTypes()[0];
            for (Object value : effectValuesFor(parameter, effectHandle)) {
                try {
                    method.invoke(tile, value);
                    return true;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean trySetEffectField(Object tile, java.lang.reflect.Field field, Object effectHandle) {
        try {
            field.setAccessible(true);
            for (Object value : effectValuesFor(field.getType(), effectHandle)) {
                try {
                    field.set(tile, value);
                    return true;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private List<Object> effectValuesFor(Class<?> targetType, Object effectHandle) {
        List<Object> values = new ArrayList<>();
        if (targetType == null || effectHandle == null) {
            return values;
        }
        if (java.util.Optional.class.isAssignableFrom(targetType)) {
            Object holder = effectHandle.getClass().getName().toLowerCase(Locale.ROOT).contains("holder")
                    ? effectHandle
                    : invokeNoArg(effectHandle, "builtInRegistryHolder");
            if (holder != null) {
                values.add(java.util.Optional.of(holder));
            }
            Object unwrapped = invokeNoArg(effectHandle, "value");
            if (unwrapped != null && unwrapped != effectHandle) {
                Object unwrappedHolder = invokeNoArg(unwrapped, "builtInRegistryHolder");
                if (unwrappedHolder != null) {
                    values.add(java.util.Optional.of(unwrappedHolder));
                }
                values.add(java.util.Optional.of(unwrapped));
            }
            if (holder != effectHandle) {
                values.add(java.util.Optional.of(effectHandle));
            }
            return values;
        }
        if (targetType.isAssignableFrom(effectHandle.getClass())) {
            values.add(effectHandle);
        }
        Object holder = invokeNoArg(effectHandle, "builtInRegistryHolder");
        if (holder != null && targetType.isAssignableFrom(holder.getClass())) {
            values.add(holder);
        }
        Object unwrapped = invokeNoArg(effectHandle, "value");
        if (unwrapped != null && targetType.isAssignableFrom(unwrapped.getClass())) {
            values.add(unwrapped);
        }
        return values;
    }

    private List<java.lang.reflect.Method> allMethods(Class<?> type) {
        List<java.lang.reflect.Method> methods = new ArrayList<>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (java.lang.reflect.Method method : current.getDeclaredMethods()) {
                methods.add(method);
            }
        }
        return methods;
    }

    private List<java.lang.reflect.Field> allFields(Class<?> type) {
        List<java.lang.reflect.Field> fields = new ArrayList<>();
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (java.lang.reflect.Field field : current.getDeclaredFields()) {
                fields.add(field);
            }
        }
        return fields;
    }

    private Object invokeNoArg(Object target, String methodName) {
        if (target == null || methodName == null) {
            return null;
        }
        for (java.lang.reflect.Method method : allMethods(target.getClass())) {
            if (!method.getName().equals(methodName) || method.getParameterCount() != 0) {
                continue;
            }
            try {
                method.setAccessible(true);
                return method.invoke(target);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private Object invokeMethod(Object target, String methodName, Object... args) {
        if (target == null || methodName == null) {
            return null;
        }
        outer:
        for (java.lang.reflect.Method method : allMethods(target.getClass())) {
            if (!method.getName().equals(methodName) || method.getParameterCount() != args.length) {
                continue;
            }
            Class<?>[] parameters = method.getParameterTypes();
            for (int i = 0; i < parameters.length; i++) {
                if (args[i] != null && !parameters[i].isAssignableFrom(args[i].getClass())) {
                    continue outer;
                }
            }
            try {
                method.setAccessible(true);
                return method.invoke(target, args);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private void markNmsBlockEntityChanged(Object level, Object pos, Object tile) {
        try {
            invokeMethod(tile, "setChanged");
        } catch (Throwable ignored) {
        }
        try {
            Object state = invokeMethod(level, "getBlockState", pos);
            if (state != null) {
                for (java.lang.reflect.Method method : allMethods(level.getClass())) {
                    if (!method.getName().equals("sendBlockUpdated") || method.getParameterCount() != 4) {
                        continue;
                    }
                    try {
                        method.setAccessible(true);
                        method.invoke(level, pos, state, state, 3);
                        break;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }


    private boolean writeBeaconSelectionData(org.bukkit.block.Block block, PotionEffectType primary, PotionEffectType secondary) {
        if (block == null || primary == null) {
            return false;
        }
        String primaryKey = vanillaBeaconEffectKey(primary);
        String secondaryKey = secondary == null ? null : vanillaBeaconEffectKey(secondary);

        // Use the exact command shape proven manually on Paper:
        //   /data modify block x y z primary_effect set value "minecraft:haste"
        // The earlier /data merge form did not produce a real primary_effect entry
        // on this runtime.
        boolean primaryOk = dispatchBeaconDataCommand(block, "data modify block "
                + block.getX() + " " + block.getY() + " " + block.getZ()
                + " primary_effect set value \"" + primaryKey + "\"");

        boolean secondaryOk;
        if (secondaryKey == null || secondaryKey.isBlank()) {
            secondaryOk = dispatchBeaconDataCommand(block, "data remove block "
                    + block.getX() + " " + block.getY() + " " + block.getZ() + " secondary_effect");
        } else {
            secondaryOk = dispatchBeaconDataCommand(block, "data modify block "
                    + block.getX() + " " + block.getY() + " " + block.getZ()
                    + " secondary_effect set value \"" + secondaryKey + "\"");
        }
        return primaryOk && secondaryOk;
    }

    private boolean dispatchBeaconDataCommand(org.bukkit.block.Block block, String command) {
        return dataCommandDispatcher.dispatch(block, command, "beacon");
    }

    private String vanillaBeaconEffectKey(PotionEffectType type) {
        String key = potionEffectKey(type);
        return switch (key) {
            case "minecraft:fast_digging" -> "minecraft:haste";
            case "minecraft:increase_damage" -> "minecraft:strength";
            case "minecraft:jump" -> "minecraft:jump_boost";
            case "minecraft:damage_resistance" -> "minecraft:resistance";
            default -> key;
        };
    }

    private String vanillaDimensionId(World world) {
        if (world == null) {
            return null;
        }
        try {
            return switch (world.getEnvironment()) {
                case NORMAL -> "minecraft:overworld";
                case NETHER -> "minecraft:the_nether";
                case THE_END -> "minecraft:the_end";
                default -> null;
            };
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String beaconGuiData(int tier, PotionEffectType primary, PotionEffectType secondary) {
        String data = WorkstationDataCodec.putInt(null, "beacon_tier", tier);
        data = WorkstationDataCodec.putInt(data, "beacon_primary_id", beaconEffectId(primary));
        data = WorkstationDataCodec.putInt(data, "beacon_secondary_id", beaconEffectId(secondary));
        if (primary != null) {
            data = WorkstationDataCodec.put(data, "beacon_primary_key", potionEffectKey(primary));
        }
        if (secondary != null) {
            data = WorkstationDataCodec.put(data, "beacon_secondary_key", potionEffectKey(secondary));
        }
        return data;
    }

    private boolean sameBeaconEffect(PotionEffectType actual, PotionEffectType expected) {
        if (actual == null || expected == null) {
            return actual == expected;
        }
        return potionEffectKey(actual).equals(potionEffectKey(expected));
    }

    private boolean isBeaconPayment(ItemStack stack) {
        if (!isUsableInput(stack)) {
            return false;
        }
        Material material = stack.getType();
        return material == Material.IRON_INGOT || material == Material.GOLD_INGOT || material == Material.EMERALD
                || material == Material.DIAMOND || material == Material.NETHERITE_INGOT;
    }

    private boolean isValidBeaconPrimary(PotionEffectType type, int tier) {
        String key = potionEffectKey(type);
        return switch (key) {
            case "minecraft:speed", "minecraft:haste" -> tier >= 1;
            case "minecraft:resistance", "minecraft:jump_boost" -> tier >= 2;
            case "minecraft:strength" -> tier >= 3;
            default -> false;
        };
    }

    private boolean isValidBeaconSecondary(PotionEffectType primary, PotionEffectType secondary, int tier) {
        if (tier < 4 || secondary == null) {
            return false;
        }
        String key = potionEffectKey(secondary);
        return "minecraft:regeneration".equals(key) || secondary.equals(primary);
    }

    private int beaconEffectId(PotionEffectType type) {
        if (type == null) {
            return -1;
        }
        String key = potionEffectKey(type);
        return switch (key) {
            case "minecraft:speed" -> 1;
            case "minecraft:slowness" -> 2;
            case "minecraft:haste" -> 3;
            case "minecraft:mining_fatigue" -> 4;
            case "minecraft:strength" -> 5;
            case "minecraft:instant_health" -> 6;
            case "minecraft:instant_damage" -> 7;
            case "minecraft:jump_boost" -> 8;
            case "minecraft:nausea" -> 9;
            case "minecraft:regeneration" -> 10;
            case "minecraft:resistance" -> 11;
            default -> -1;
        };
    }

    private PotionEffectType potionEffectByKey(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String normalized = key.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("minecraft:")) {
            normalized = normalized.substring("minecraft:".length());
        }
        normalized = switch (normalized) {
            case "swiftness", "long_swiftness", "strong_swiftness" -> "speed";
            case "leaping", "long_leaping", "strong_leaping" -> "jump_boost";
            case "fast_digging" -> "haste";
            case "increase_damage" -> "strength";
            case "jump" -> "jump_boost";
            case "damage_resistance" -> "resistance";
            case "long_strength", "strong_strength" -> "strength";
            case "long_regeneration", "strong_regeneration" -> "regeneration";
            default -> normalized;
        };
        try {
            PotionEffectType type = Registry.MOB_EFFECT.get(NamespacedKey.minecraft(normalized));
            if (type != null) {
                return type;
            }
        } catch (Throwable ignored) {
        }
        for (String candidate : potionEffectLegacyNames(normalized)) {
            try {
                PotionEffectType type = PotionEffectType.getByName(candidate);
                if (type != null) {
                    return type;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private List<String> potionEffectLegacyNames(String normalized) {
        if (normalized == null || normalized.isBlank()) {
            return List.of();
        }
        String upper = normalized.toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "haste" -> List.of("HASTE", "FAST_DIGGING");
            case "strength" -> List.of("STRENGTH", "INCREASE_DAMAGE");
            case "jump_boost" -> List.of("JUMP_BOOST", "JUMP");
            case "resistance" -> List.of("RESISTANCE", "DAMAGE_RESISTANCE");
            default -> List.of(upper);
        };
    }

    private String potionEffectKey(PotionEffectType type) {
        if (type == null) {
            return "";
        }
        try {
            NamespacedKey key = type.getKey();
            return key == null ? "" : key.toString();
        } catch (Throwable ignored) {
            return String.valueOf(type).toLowerCase(Locale.ROOT);
        }
    }


    private boolean isGatewayCreative(String actionData) {
        if (WorkstationDataCodec.getInt(actionData, "gateway_creative", 0) != 0) {
            return true;
        }
        String mode = WorkstationDataCodec.get(actionData, "gateway_gamemode");
        return mode != null && mode.equalsIgnoreCase("creative");
    }

    private int enchantingPower(World world, org.bukkit.block.Block table) {
        if (world == null || table == null) {
            return 0;
        }
        int count = 0;
        int x = table.getX();
        int y = table.getY();
        int z = table.getZ();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (Math.abs(dx) != 2 && Math.abs(dz) != 2) {
                    continue;
                }
                if (world.getBlockAt(x + dx, y, z + dz).getType() == Material.BOOKSHELF
                        || world.getBlockAt(x + dx, y + 1, z + dz).getType() == Material.BOOKSHELF) {
                    count++;
                }
            }
        }
        return Math.min(15, count);
    }

    private int enchantSeed(UUID playerId, org.bukkit.block.Block block, ItemStack item) {
        int hash = playerId == null ? 0 : playerId.hashCode();
        if (block != null) {
            hash = 31 * hash + block.getX();
            hash = 31 * hash + block.getY();
            hash = 31 * hash + block.getZ();
        }
        if (item != null) {
            hash = 31 * hash + item.getType().ordinal();
            hash = 31 * hash + item.getAmount();
        }
        return Math.abs(hash) & 0x7FFF;
    }

    private int[] enchantmentCosts(ItemStack item, ItemStack lapis, int power, int seed) {
        int[] costs = new int[]{0, 0, 0};
        if (!canUseEnchantingTable(item)) {
            return costs;
        }
        // Vanilla enchanting still offers low-level enchants without any bookshelves, and the
        // offer list is visible before lapis is present. Lapis is validated only when a button is
        // actually clicked. The old code tied offers to both bookshelf power and lapis, which made
        // zero-bookshelf tables look disabled and made fast insert+click sequences easier to lose.
        int effectivePower = Math.max(0, Math.min(15, power));
        Random random = new Random(seed);
        for (int i = 0; i < 3; i++) {
            int base = random.nextInt(8) + 1 + (effectivePower >> 1) + random.nextInt(effectivePower + 1);
            if (i == 0) {
                costs[i] = Math.max(1, base / 3);
            } else if (i == 1) {
                costs[i] = Math.max(1, (base * 2) / 3 + 1);
            } else {
                costs[i] = Math.max(1, Math.max(base, effectivePower * 2));
            }
            costs[i] = Math.min(30, costs[i]);
        }
        return costs;
    }

    private boolean canUseEnchantingTable(ItemStack item) {
        if (!isUsableInput(item) || item.getAmount() != 1 || item.getType() == Material.ENCHANTED_BOOK) {
            return false;
        }
        if (!item.getEnchantments().isEmpty()) {
            return false;
        }
        for (Enchantment enchantment : Registry.ENCHANTMENT) {
            try {
                if (enchantment.canEnchantItem(item)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
        }
        return item.getType() == Material.BOOK;
    }

    private EnchantmentOffer[] enchantmentOffers(ItemStack item, int[] costs, int seed) {
        EnchantmentOffer[] offers = new EnchantmentOffer[]{null, null, null};
        if (!canUseEnchantingTable(item) || costs == null) {
            return offers;
        }
        List<Enchantment> valid = validEnchantmentsForEnchantingTable(item);
        if (valid.isEmpty()) {
            return offers;
        }
        for (int i = 0; i < 3; i++) {
            int cost = i < costs.length ? costs[i] : 0;
            if (cost <= 0) {
                continue;
            }
            Random random = new Random(seed + (i * 9973L));
            Enchantment enchantment = valid.get(random.nextInt(valid.size()));
            int level = enchantmentLevelForOffer(enchantment, cost, i);
            offers[i] = new EnchantmentOffer(enchantment, level);
        }
        return offers;
    }

    private List<Enchantment> validEnchantmentsForEnchantingTable(ItemStack item) {
        if (!isUsableInput(item)) {
            return List.of();
        }
        List<Enchantment> valid = new ArrayList<>();
        for (Enchantment enchantment : Registry.ENCHANTMENT) {
            if (enchantment == null) {
                continue;
            }
            try {
                if (item.getType() == Material.BOOK || enchantment.canEnchantItem(item)) {
                    valid.add(enchantment);
                }
            } catch (Throwable ignored) {
            }
        }
        valid.sort(Comparator.comparing(this::enchantmentKey));
        return valid;
    }

    private int enchantmentLevelForOffer(Enchantment enchantment, int cost, int button) {
        if (enchantment == null) {
            return -1;
        }
        int max = Math.max(1, enchantment.getMaxLevel());
        int scaled = Math.max(1, (cost + 9) / 10 + Math.max(0, button));
        return Math.max(1, Math.min(max, scaled));
    }

    private ItemStack enchantTableResult(ItemStack item, EnchantmentOffer offer) {
        if (!canUseEnchantingTable(item) || offer == null || offer.enchantment() == null || offer.level() <= 0) {
            return null;
        }
        if (item.getType() == Material.BOOK) {
            ItemStack book = new ItemStack(Material.ENCHANTED_BOOK, 1);
            ItemMeta meta = book.getItemMeta();
            if (meta instanceof EnchantmentStorageMeta storageMeta) {
                storageMeta.addStoredEnchant(offer.enchantment(), offer.level(), true);
                book.setItemMeta(storageMeta);
            }
            return book;
        }
        ItemStack result = item.clone();
        result.setAmount(1);
        try {
            result.addEnchantment(offer.enchantment(), offer.level());
        } catch (Throwable ignored) {
            result.addUnsafeEnchantment(offer.enchantment(), offer.level());
        }
        return result;
    }

    private String enchantGuiData(int seed, int[] costs, EnchantmentOffer[] offers) {
        String data = WorkstationDataCodec.putInt(null, "enchant_seed", seed);
        for (int i = 0; i < 3; i++) {
            int cost = costs == null || i >= costs.length ? 0 : costs[i];
            EnchantmentOffer offer = offers == null || i >= offers.length ? null : offers[i];
            data = WorkstationDataCodec.putInt(data, "enchant_cost_" + i, cost);
            data = WorkstationDataCodec.putInt(data, "enchant_lapis_cost_" + i, i + 1);
            data = WorkstationDataCodec.putInt(data, "enchant_id_" + i, offer == null ? -1 : 0);
            data = WorkstationDataCodec.putInt(data, "enchant_level_" + i, offer == null ? -1 : offer.level());
            if (offer != null && offer.enchantment() != null) {
                data = WorkstationDataCodec.put(data, "enchant_key_" + i, enchantmentKey(offer.enchantment()));
            }
        }
        return data;
    }

    private String enchantmentKey(Enchantment enchantment) {
        if (enchantment == null) {
            return "";
        }
        try {
            NamespacedKey key = enchantment.getKey();
            return key == null ? String.valueOf(enchantment).toLowerCase(Locale.ROOT) : key.toString();
        } catch (Throwable ignored) {
            return String.valueOf(enchantment).toLowerCase(Locale.ROOT);
        }
    }

    private AnvilComputation anvilResult(ItemStack first, ItemStack second, String rename) {
        if (!isUsableInput(first)) {
            return new AnvilComputation(null, 0);
        }
        ItemStack result = first.clone();
        result.setAmount(1);
        int cost = 0;
        boolean changed = false;
        if (isUsableInput(second)) {
            if (first.getType() == second.getType() && first.getType().getMaxDurability() > 0) {
                int beforeDamage = itemDamage(result);
                repairAnvilDamage(result, first, second);
                if (itemDamage(result) < beforeDamage) {
                    cost += 2;
                    changed = true;
                }
            }
            EnchantmentMergeResult merge = mergeAnvilEnchantments(result, second);
            cost += merge.cost();
            changed |= merge.changed();
        }
        if (rename != null) {
            int renameCost = applyAnvilRename(result, rename);
            cost += renameCost;
            changed |= renameCost > 0;
        }
        // Vanilla anvils do not expose a result when the second slot is an incompatible
        // enchanted book/item and no rename/repair/enchantment operation was actually applied.
        // Returning the unchanged first item here would let the gateway consume the book and
        // hand the player a no-op result, which is exactly the data loss we need to prevent.
        if (!changed) {
            return new AnvilComputation(null, 0);
        }
        return new AnvilComputation(result, Math.max(0, cost));
    }

    private void repairAnvilDamage(ItemStack result, ItemStack first, ItemStack second) {
        ItemMeta resultMeta = result.getItemMeta();
        if (!(resultMeta instanceof org.bukkit.inventory.meta.Damageable resultDamageable)) {
            return;
        }
        int max = result.getType().getMaxDurability();
        int firstDamage = itemDamage(first);
        int secondDamage = itemDamage(second);
        int remaining = Math.max(0, max - firstDamage) + Math.max(0, max - secondDamage) + max * 12 / 100;
        resultDamageable.setDamage(Math.max(0, max - Math.min(max, remaining)));
        result.setItemMeta(resultMeta);
    }

    private int itemDamage(ItemStack item) {
        ItemMeta meta = item == null ? null : item.getItemMeta();
        return meta instanceof org.bukkit.inventory.meta.Damageable damageable ? damageable.getDamage() : 0;
    }

    private EnchantmentMergeResult mergeAnvilEnchantments(ItemStack result, ItemStack second) {
        Map<Enchantment, Integer> incoming = new LinkedHashMap<>(second.getEnchantments());
        ItemMeta secondMeta = second.getItemMeta();
        if (secondMeta instanceof EnchantmentStorageMeta storageMeta) {
            incoming.putAll(storageMeta.getStoredEnchants());
        }
        int cost = 0;
        boolean changed = false;
        for (Map.Entry<Enchantment, Integer> entry : incoming.entrySet()) {
            Enchantment enchantment = entry.getKey();
            if (enchantment == null || !canApplyAnvilEnchantment(result, enchantment)) {
                continue;
            }
            int current = result.getEnchantmentLevel(enchantment);
            int level = Math.max(1, entry.getValue() == null ? 1 : entry.getValue());
            int target = current == level ? Math.min(enchantment.getMaxLevel(), current + 1) : Math.max(current, level);
            target = Math.min(Math.max(1, enchantment.getMaxLevel()), target);
            if (target <= current) {
                continue;
            }
            result.addUnsafeEnchantment(enchantment, target);
            cost += Math.max(1, target);
            changed = true;
        }
        return new EnchantmentMergeResult(cost, changed);
    }

    private boolean canApplyAnvilEnchantment(ItemStack target, Enchantment incoming) {
        if (!isUsableInput(target) || incoming == null) {
            return false;
        }
        if (target.getType() == Material.BOOK || target.getType() == Material.ENCHANTED_BOOK) {
            return true;
        }
        try {
            if (!incoming.canEnchantItem(target)) {
                return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
        for (Enchantment existing : target.getEnchantments().keySet()) {
            if (existing == null || existing.equals(incoming)) {
                continue;
            }
            try {
                if (existing.conflictsWith(incoming) || incoming.conflictsWith(existing)) {
                    return false;
                }
            } catch (Throwable ignored) {
                return false;
            }
        }
        return true;
    }

    private int applyAnvilRename(ItemStack result, String rename) {
        String clean = rename == null ? "" : rename.trim();
        ItemMeta meta = result.getItemMeta();
        if (meta == null) {
            return 0;
        }
        String current = meta.hasDisplayName() ? meta.getDisplayName() : "";
        if (clean.equals(current)) {
            return 0;
        }
        if (clean.isBlank()) {
            meta.setDisplayName(null);
        } else {
            meta.setDisplayName(clean);
        }
        result.setItemMeta(meta);
        return 1;
    }

    private List<PatternType> loomPatterns(ItemStack patternItem) {
        List<PatternType> patterns = new ArrayList<>();
        PatternType[] all = PatternType.values();
        for (PatternType pattern : all) {
            String id = pattern.getIdentifier();
            if (id == null || "base".equalsIgnoreCase(id)) {
                continue;
            }
            if (!isUsableInput(patternItem) && isSpecialLoomPattern(pattern)) {
                continue;
            }
            if (isUsableInput(patternItem) && !patternItemAllowsPattern(patternItem.getType(), pattern)) {
                continue;
            }
            patterns.add(pattern);
        }
        return patterns;
    }

    private boolean isSpecialLoomPattern(PatternType pattern) {
        String id = pattern == null ? "" : pattern.getIdentifier().toLowerCase(Locale.ROOT);
        return id.equals("creeper") || id.equals("skull") || id.equals("mojang") || id.equals("globe")
                || id.equals("piglin") || id.equals("flow") || id.equals("guster");
    }

    private boolean patternItemAllowsPattern(Material material, PatternType pattern) {
        if (material == null || pattern == null) {
            return false;
        }
        String id = pattern.getIdentifier().toLowerCase(Locale.ROOT);
        return switch (material) {
            case CREEPER_BANNER_PATTERN -> id.equals("creeper");
            case SKULL_BANNER_PATTERN -> id.equals("skull");
            case MOJANG_BANNER_PATTERN -> id.equals("mojang");
            case GLOBE_BANNER_PATTERN -> id.equals("globe");
            case PIGLIN_BANNER_PATTERN -> id.equals("piglin");
            case FLOW_BANNER_PATTERN -> id.equals("flow");
            case GUSTER_BANNER_PATTERN -> id.equals("guster");
            default -> !isSpecialLoomPattern(pattern);
        };
    }

    private List<WorkstationRecipeOption> loomRecipeOptions(ItemStack banner, ItemStack dye, ItemStack patternItem, List<PatternType> patterns) {
        if (!isLoomInputReady(banner, dye) || patterns == null || patterns.isEmpty()) {
            return List.of();
        }
        List<WorkstationRecipeOption> options = new ArrayList<>();
        for (int i = 0; i < patterns.size(); i++) {
            ItemStack result = loomResult(banner, dye, patterns.get(i));
            if (!isUsableResult(result)) {
                continue;
            }
            options.add(new WorkstationRecipeOption(i, "loom:" + i, null, PaperItemStackCodec.itemSnapshotForStack(-1, result, null)));
        }
        return options;
    }

    private boolean isLoomInputReady(ItemStack banner, ItemStack dye) {
        return isUsableInput(banner) && banner.getType().name().endsWith("_BANNER")
                && isUsableInput(dye) && dye.getType().name().endsWith("_DYE")
                && bannerPatternCount(banner) < 6;
    }

    private int bannerPatternCount(ItemStack banner) {
        ItemMeta meta = banner == null ? null : banner.getItemMeta();
        return meta instanceof BannerMeta bannerMeta ? bannerMeta.numberOfPatterns() : 0;
    }

    private ItemStack loomResult(ItemStack banner, ItemStack dye, PatternType pattern) {
        if (!isLoomInputReady(banner, dye) || pattern == null) {
            return null;
        }
        DyeColor color = dyeColorFromMaterial(dye.getType());
        if (color == null) {
            return null;
        }
        ItemStack result = banner.clone();
        result.setAmount(1);
        ItemMeta meta = result.getItemMeta();
        if (!(meta instanceof BannerMeta bannerMeta)) {
            return null;
        }
        bannerMeta.addPattern(new Pattern(color, pattern));
        result.setItemMeta(bannerMeta);
        return result;
    }

    private DyeColor dyeColorFromMaterial(Material material) {
        if (material == null || !material.name().endsWith("_DYE")) {
            return null;
        }
        String name = material.name().substring(0, material.name().length() - "_DYE".length());
        try {
            return DyeColor.valueOf(name);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private int safeParseInt(String text, int fallback) {
        try {
            return Integer.parseInt(text);
        } catch (Exception ignored) {
            return fallback;
        }
    }

    private record AnvilComputation(ItemStack result, int cost) {
    }

    private record EnchantmentMergeResult(int cost, boolean changed) {
    }

    private record EnchantmentOffer(Enchantment enchantment, int level) {
    }

    private ItemStack smithingResultForRecipe(SmithingRecipe recipe, ItemStack template, ItemStack base, ItemStack addition) {
        if (recipe == null) {
            return null;
        }
        if (recipe instanceof SmithingTrimRecipe trimRecipe) {
            return smithingTrimResult(trimRecipe, base, addition);
        }
        ItemStack result = recipe.getResult();
        return isUsableResult(result) ? result.clone() : null;
    }

    private ItemStack smithingTrimResult(SmithingTrimRecipe recipe, ItemStack base, ItemStack addition) {
        if (recipe == null || !isUsableInput(base) || !isUsableInput(addition)) {
            return null;
        }
        ItemStack result = base.clone();
        result.setAmount(1);
        ItemMeta meta = result.getItemMeta();
        if (!(meta instanceof ArmorMeta armorMeta)) {
            return null;
        }
        TrimMaterial trimMaterial = trimMaterialForSmithingAddition(addition.getType());
        TrimPattern trimPattern = recipe.getTrimPattern();
        if (trimMaterial == null || trimPattern == null) {
            return null;
        }
        armorMeta.setTrim(new ArmorTrim(trimMaterial, trimPattern));
        result.setItemMeta(armorMeta);
        return result;
    }

    @SuppressWarnings("deprecation")
    private TrimMaterial trimMaterialForSmithingAddition(Material material) {
        String key = trimMaterialKeyForSmithingAddition(material);
        if (key == null) {
            return null;
        }
        try {
            return Registry.TRIM_MATERIAL.get(NamespacedKey.minecraft(key));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String trimMaterialKeyForSmithingAddition(Material material) {
        if (material == null) {
            return null;
        }
        return switch (material.getKey().getKey()) {
            case "amethyst_shard" -> "amethyst";
            case "copper_ingot" -> "copper";
            case "diamond" -> "diamond";
            case "emerald" -> "emerald";
            case "gold_ingot" -> "gold";
            case "iron_ingot" -> "iron";
            case "lapis_lazuli" -> "lapis";
            case "netherite_ingot" -> "netherite";
            case "quartz" -> "quartz";
            case "redstone" -> "redstone";
            case "resin_brick" -> "resin";
            default -> null;
        };
    }

    private SmithingRecipe findSmithingRecipe(ItemStack template, ItemStack base, ItemStack addition) {
        if (!isUsableInput(base)) {
            return null;
        }
        Iterator<Recipe> iterator = Bukkit.recipeIterator();
        while (iterator.hasNext()) {
            Recipe recipe = iterator.next();
            if (!(recipe instanceof SmithingRecipe smithingRecipe)) {
                continue;
            }
            RecipeChoice templateChoice = null;
            if (recipe instanceof SmithingTransformRecipe transformRecipe) {
                templateChoice = transformRecipe.getTemplate();
            } else {
                try {
                    Object value = recipe.getClass().getMethod("getTemplate").invoke(recipe);
                    if (value instanceof RecipeChoice choice) {
                        templateChoice = choice;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (!matchesChoice(templateChoice, template)) {
                continue;
            }
            if (!matchesChoice(smithingRecipe.getBase(), base)) {
                continue;
            }
            if (!matchesChoice(smithingRecipe.getAddition(), addition)) {
                continue;
            }
            return smithingRecipe;
        }
        return null;
    }

    private boolean matchesChoice(RecipeChoice choice, ItemStack item) {
        if (choice == null) {
            return !isUsableInput(item);
        }
        try {
            RecipeChoice empty = RecipeChoice.empty();
            if (choice == empty || choice.equals(empty)) {
                return !isUsableInput(item);
            }
        } catch (Throwable ignored) {
        }
        return isUsableInput(item) && choice.test(item);
    }

    private ItemStack[] workstationContentsFromRequest(List<BlockEntityItemSnapshot> items, int inventorySize) {
        ItemStack[] contents = new ItemStack[inventorySize];
        if (items == null) {
            return contents;
        }
        for (BlockEntityItemSnapshot item : items) {
            if (item == null || item.slot() < 0 || item.slot() >= contents.length || item.amount() <= 0) {
                continue;
            }
            ItemStack stack = PaperItemStackCodec.itemStackFromMeshPayload(item.item(), item.amount(), item.itemStackData(), item.itemData());
            if (stack != null && !stack.getType().isAir()) {
                contents[item.slot()] = stack;
            }
        }
        return contents;
    }

    private WorkstationSnapshot workstationSnapshot(org.bukkit.block.Block block,
                                                    String type,
                                                    int inventorySize,
                                                    ItemStack[] contents,
                                                    ItemStack result,
                                                    String selectedRecipeKey,
                                                    List<WorkstationRecipeOption> recipeOptions,
                                                    String guiData) {
        List<BlockEntityItemSnapshot> items = new ArrayList<>();
        int resultSlot = workstationResultSlot(type);
        for (int slot : workstationInputSlots(type)) {
            if (slot >= 0 && slot < contents.length) {
                BlockEntityItemSnapshot snapshot = PaperItemStackCodec.itemSnapshotForStack(slot, contents[slot], null);
                if (snapshot != null) {
                    items.add(snapshot);
                }
            }
        }
        BlockEntityItemSnapshot resultSnapshot = PaperItemStackCodec.itemSnapshotForStack(resultSlot, result, null);
        if (resultSnapshot != null) {
            items.add(appendRole(resultSnapshot, "role=workstation_result"));
        }
        return new WorkstationSnapshot(
                config().shardId,
                block.getX(),
                block.getY(),
                block.getZ(),
                type,
                inventorySize,
                items,
                selectedRecipeKey,
                recipeOptions,
                System.currentTimeMillis(),
                revisionSequence.getAsLong(),
                guiData);
    }

    private BlockEntityItemSnapshot appendRole(BlockEntityItemSnapshot snapshot, String role) {
        if (snapshot == null) {
            return null;
        }
        return new BlockEntityItemSnapshot(
                snapshot.slot(),
                snapshot.item(),
                snapshot.amount(),
                snapshot.displayName(),
                snapshot.itemStackData(),
                PaperItemStackCodec.appendStructuredItemData(snapshot.itemData(), role));
    }

    private int workstationInventorySize(String type) {
        return switch (type == null ? "" : type.toLowerCase(Locale.ROOT)) {
            case "minecraft:crafting_table" -> 10;
            case "minecraft:stonecutter" -> 2;
            case "minecraft:smithing_table", "minecraft:loom" -> 4;
            case "minecraft:cartography_table", "minecraft:grindstone", "minecraft:anvil", "minecraft:chipped_anvil", "minecraft:damaged_anvil" -> 3;
            case "minecraft:enchanting_table" -> 2;
            case "minecraft:beacon" -> 1;
            default -> 0;
        };
    }

    private int workstationResultSlot(String type) {
        return switch (type == null ? "" : type.toLowerCase(Locale.ROOT)) {
            case "minecraft:crafting_table" -> 0;
            case "minecraft:stonecutter" -> 1;
            case "minecraft:smithing_table", "minecraft:loom" -> 3;
            case "minecraft:cartography_table", "minecraft:grindstone", "minecraft:anvil", "minecraft:chipped_anvil", "minecraft:damaged_anvil" -> 2;
            default -> -1;
        };
    }

    private int[] workstationInputSlots(String type) {
        return switch (type == null ? "" : type.toLowerCase(Locale.ROOT)) {
            case "minecraft:crafting_table" -> new int[]{1,2,3,4,5,6,7,8,9};
            case "minecraft:stonecutter", "minecraft:beacon" -> new int[]{0};
            case "minecraft:smithing_table", "minecraft:loom" -> new int[]{0,1,2};
            case "minecraft:cartography_table", "minecraft:grindstone", "minecraft:anvil", "minecraft:chipped_anvil", "minecraft:damaged_anvil", "minecraft:enchanting_table" -> new int[]{0,1};
            default -> new int[0];
        };
    }

    private boolean isWorkstationMaterial(Material material) {
        return material == Material.CRAFTING_TABLE
                || material == Material.STONECUTTER
                || material == Material.SMITHING_TABLE
                || material == Material.CARTOGRAPHY_TABLE
                || material == Material.GRINDSTONE
                || material == Material.BEACON
                || material == Material.ENCHANTING_TABLE
                || material == Material.ANVIL
                || material == Material.CHIPPED_ANVIL
                || material == Material.DAMAGED_ANVIL
                || material == Material.LOOM;
    }

    private ItemStack[] craftingMatrixFromContents(ItemStack[] contents) {
        ItemStack[] matrix = new ItemStack[9];
        for (int i = 0; i < 9 && 1 + i < contents.length; i++) {
            matrix[i] = cloneOrNull(contents[1 + i]);
        }
        return matrix;
    }

    private ItemStack[] cloneContents(ItemStack[] contents) {
        if (contents == null) {
            return new ItemStack[0];
        }
        ItemStack[] copy = new ItemStack[contents.length];
        for (int i = 0; i < contents.length; i++) {
            copy[i] = cloneOrNull(contents[i]);
        }
        return copy;
    }

    private ItemStack cloneOrNull(ItemStack stack) {
        return stack == null || stack.getType().isAir() || stack.getAmount() <= 0 ? null : stack.clone();
    }

    private boolean isUsableInput(ItemStack stack) {
        return stack != null && !stack.getType().isAir() && stack.getAmount() > 0;
    }

    private boolean isUsableResult(ItemStack stack) {
        return stack != null && !stack.getType().isAir() && stack.getAmount() > 0;
    }

    private ItemStack decrementPaperStack(ItemStack stack, int amount) {
        if (!isUsableInput(stack) || amount <= 0) {
            return null;
        }
        ItemStack copy = stack.clone();
        int remaining = copy.getAmount() - amount;
        if (remaining <= 0) {
            return null;
        }
        copy.setAmount(remaining);
        return copy;
    }

    private record WorkstationComputation(boolean ok,
                                          ItemStack[] contents,
                                          ItemStack previewResult,
                                          ItemStack takenResult,
                                          String selectedRecipeKey,
                                          List<WorkstationRecipeOption> recipeOptions,
                                          String guiData,
                                          String message) {
        static WorkstationComputation ok(ItemStack[] contents, ItemStack previewResult, ItemStack takenResult, String selectedRecipeKey) {
            return ok(contents, previewResult, takenResult, selectedRecipeKey, List.of(), null);
        }

        static WorkstationComputation ok(ItemStack[] contents,
                                         ItemStack previewResult,
                                         ItemStack takenResult,
                                         String selectedRecipeKey,
                                         List<WorkstationRecipeOption> recipeOptions) {
            return ok(contents, previewResult, takenResult, selectedRecipeKey, recipeOptions, null);
        }

        static WorkstationComputation ok(ItemStack[] contents,
                                         ItemStack previewResult,
                                         ItemStack takenResult,
                                         String selectedRecipeKey,
                                         List<WorkstationRecipeOption> recipeOptions,
                                         String guiData) {
            return new WorkstationComputation(true, contents, previewResult, takenResult, selectedRecipeKey,
                    recipeOptions == null ? List.of() : List.copyOf(recipeOptions), guiData, "ok");
        }

        static WorkstationComputation fail(ItemStack[] contents, ItemStack previewResult, ItemStack takenResult, String selectedRecipeKey, String message) {
            return fail(contents, previewResult, takenResult, selectedRecipeKey, message, List.of(), null);
        }

        static WorkstationComputation fail(ItemStack[] contents,
                                           ItemStack previewResult,
                                           ItemStack takenResult,
                                           String selectedRecipeKey,
                                           String message,
                                           List<WorkstationRecipeOption> recipeOptions,
                                           String guiData) {
            return new WorkstationComputation(false, contents, previewResult, takenResult, selectedRecipeKey,
                    recipeOptions == null ? List.of() : List.copyOf(recipeOptions), guiData,
                    message == null ? "failed" : message);
        }
    }



    private record BeaconSelectionState(PotionEffectType primary, PotionEffectType secondary) {}
}
