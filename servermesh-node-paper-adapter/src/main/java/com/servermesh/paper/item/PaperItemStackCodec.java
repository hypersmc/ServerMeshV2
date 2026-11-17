package com.servermesh.paper.item;

import com.servermesh.common.blockentity.ArmorTrimItemData;
import com.servermesh.common.blockentity.BannerPatternItemData;
import com.servermesh.common.blockentity.EnchantmentItemData;
import com.servermesh.common.blockentity.BlockEntityItemSnapshot;
import com.servermesh.common.blockentity.PotionItemData;

import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.banner.Pattern;
import org.bukkit.block.banner.PatternType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ArmorMeta;
import org.bukkit.inventory.meta.BannerMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.inventory.meta.trim.TrimMaterial;
import org.bukkit.inventory.meta.trim.TrimPattern;
import org.bukkit.potion.PotionData;
import org.bukkit.potion.PotionType;
import org.bukkit.util.io.BukkitObjectInputStream;
import org.bukkit.util.io.BukkitObjectOutputStream;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Encodes and decodes Paper ItemStack data for the ServerMesh wire protocol.
 */
public final class PaperItemStackCodec {
    private PaperItemStackCodec() {
    }


    public static BlockEntityItemSnapshot itemSnapshotForStack(int slot, ItemStack item, Material containerMaterial) {
        if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
            return null;
        }
        return new BlockEntityItemSnapshot(
                slot,
                item.getType().getKey().toString(),
                item.getAmount(),
                itemDisplayName(item),
                encodeItemStack(item),
                structuredItemDataForPaperItem(item, containerMaterial, slot));
    }

    public static String appendStructuredItemData(String itemData, String extra) {
        if (extra == null || extra.isBlank()) {
            return itemData;
        }
        if (itemData == null || itemData.isBlank()) {
            return extra;
        }
        return itemData + ";" + extra;
    }

    public static ItemStack itemStackFromMeshPayload(String itemKey, int amount, String itemStackData) {
        return itemStackFromMeshPayload(itemKey, amount, itemStackData, null);
    }

    public static ItemStack itemStackFromMeshPayload(String itemKey, int amount, String itemStackData, String itemData) {
        ItemStack decoded = decodeItemStack(itemStackData);
        if (decoded != null && !decoded.getType().isAir()) {
            ItemStack copy = decoded.clone();
            int maxStack = Math.max(1, copy.getType().getMaxStackSize());
            copy.setAmount(Math.max(1, Math.min(amount <= 0 ? copy.getAmount() : amount, maxStack)));
            applyStructuredItemDataToPaperStack(copy, itemData);
            return copy;
        }

        Material material = materialFromKeyOrNull(itemKey);
        if (material == null || material.isAir()) {
            return null;
        }
        int stackAmount = Math.max(1, Math.min(amount <= 0 ? 1 : amount, Math.max(1, material.getMaxStackSize())));
        ItemStack stack = new ItemStack(material, stackAmount);
        applyStructuredItemDataToPaperStack(stack, itemData);
        return stack;
    }

    public static String structuredItemDataForPaperItem(ItemStack stack, Material containerMaterial, int slot) {
        if (stack == null || stack.getType().isAir()) {
            return null;
        }
        String data = null;
        if (isPotionMaterial(stack.getType())) {
            String potionKey = potionKeyFromPaperStack(stack);
            if (containerMaterial == Material.BREWING_STAND && slot >= 0 && slot <= 2
                    && (potionKey == null || potionKey.isBlank() || PotionItemData.isUncraftablePotion(potionKey))) {
                // Brewing bottle slots must never round-trip as minecraft:potion without a useful
                // potion_content. If Paper exposes an uncraftable/default potion here, normalize it to
                // water so the gateway sends a client-visible water bottle and future transactions keep
                // valid brewing input state.
                potionKey = PotionItemData.WATER;
            } else if (potionKey == null || potionKey.isBlank()) {
                potionKey = PotionItemData.WATER;
            }
            data = appendStructuredItemData(data, PotionItemData.encodePotion(potionKey));
        }
        String trimData = armorTrimDataFromPaperStack(stack);
        if (trimData != null && !trimData.isBlank()) {
            data = appendStructuredItemData(data, trimData);
        }
        String bannerData = bannerPatternDataFromPaperStack(stack);
        if (bannerData != null && !bannerData.isBlank()) {
            data = appendStructuredItemData(data, bannerData);
        }
        String enchantmentData = enchantmentDataFromPaperStack(stack);
        if (enchantmentData != null && !enchantmentData.isBlank()) {
            data = appendStructuredItemData(data, enchantmentData);
        }
        String storedEnchantmentData = storedEnchantmentDataFromPaperStack(stack);
        if (storedEnchantmentData != null && !storedEnchantmentData.isBlank()) {
            data = appendStructuredItemData(data, storedEnchantmentData);
        }
        data = appendStructuredItemData(data, PaperDurabilityItemBridge.structuredData(stack));
        if (hasVisibleEnchantments(stack)) {
            data = appendStructuredItemData(data, "enchanted=true");
        }
        return data;
    }



    private static String enchantmentDataFromPaperStack(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getEnchantments().isEmpty()) {
            return null;
        }
        List<EnchantmentItemData.Entry> entries = new ArrayList<>();
        for (Map.Entry<Enchantment, Integer> entry : stack.getEnchantments().entrySet()) {
            if (entry == null || entry.getKey() == null) {
                continue;
            }
            entries.add(new EnchantmentItemData.Entry(bukkitEnchantmentKey(entry.getKey()), entry.getValue() == null ? 1 : entry.getValue()));
        }
        return EnchantmentItemData.encodeEnchantments(entries);
    }

    private static String storedEnchantmentDataFromPaperStack(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof EnchantmentStorageMeta storageMeta) || storageMeta.getStoredEnchants().isEmpty()) {
            return null;
        }
        List<EnchantmentItemData.Entry> entries = new ArrayList<>();
        for (Map.Entry<Enchantment, Integer> entry : storageMeta.getStoredEnchants().entrySet()) {
            if (entry == null || entry.getKey() == null) {
                continue;
            }
            entries.add(new EnchantmentItemData.Entry(bukkitEnchantmentKey(entry.getKey()), entry.getValue() == null ? 1 : entry.getValue()));
        }
        return EnchantmentItemData.encodeStoredEnchantments(entries);
    }

    private static String bukkitEnchantmentKey(Enchantment enchantment) {
        if (enchantment == null) {
            return null;
        }
        try {
            NamespacedKey key = enchantment.getKey();
            return key == null ? null : key.toString();
        } catch (Throwable ignored) {
            return EnchantmentItemData.normalizeNamespacedKey(String.valueOf(enchantment));
        }
    }

    private static String bannerPatternDataFromPaperStack(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof BannerMeta bannerMeta) || bannerMeta.numberOfPatterns() <= 0) {
            return null;
        }
        List<BannerPatternItemData.Layer> layers = new ArrayList<>();
        for (Pattern pattern : bannerMeta.getPatterns()) {
            if (pattern == null || pattern.getPattern() == null || pattern.getColor() == null) {
                continue;
            }
            String patternKey = paperBannerPatternKey(pattern.getPattern());
            String colorKey = pattern.getColor().name().toLowerCase(Locale.ROOT);
            if (patternKey != null && colorKey != null) {
                layers.add(new BannerPatternItemData.Layer(patternKey, colorKey));
            }
        }
        return BannerPatternItemData.encodeLayers(layers);
    }

    private static String paperBannerPatternKey(PatternType patternType) {
        if (patternType == null) {
            return null;
        }
        try {
            NamespacedKey key = patternType.getKey();
            if (key != null) {
                return key.toString();
            }
        } catch (Throwable ignored) {
        }
        try {
            String id = patternType.getIdentifier();
            return id == null || id.isBlank() ? null : BannerPatternItemData.normalizeNamespacedKey(id);
        } catch (Throwable ignored) {
            return BannerPatternItemData.normalizeNamespacedKey(String.valueOf(patternType));
        }
    }

    private static boolean hasVisibleEnchantments(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return false;
        }
        if (!stack.getEnchantments().isEmpty()) {
            return true;
        }
        ItemMeta meta = stack.getItemMeta();
        return meta instanceof EnchantmentStorageMeta storageMeta && !storageMeta.getStoredEnchants().isEmpty();
    }

    public static String normalizeIncomingContainerItemData(Material containerMaterial, int slot, String itemData, String itemKey) {
        if (containerMaterial == Material.BREWING_STAND && slot >= 0 && slot <= 2 && isPotionBottleItem(itemKey)) {
            String potionKey = PotionItemData.potionKey(itemData);
            if (potionKey == null || potionKey.isBlank() || PotionItemData.isUncraftablePotion(potionKey)) {
                return PotionItemData.encodePotion(PotionItemData.WATER);
            }
        }
        return itemData;
    }

    private static void applyStructuredItemDataToPaperStack(ItemStack stack, String itemData) {
        if (stack == null || stack.getType().isAir() || itemData == null || itemData.isBlank()) {
            return;
        }
        applyPotionDataToPaperStack(stack, itemData);
        applyArmorTrimDataToPaperStack(stack, itemData);
        applyBannerPatternDataToPaperStack(stack, itemData);
        applyEnchantmentDataToPaperStack(stack, itemData);
        PaperDurabilityItemBridge.apply(stack, itemData);
    }



    private static void applyEnchantmentDataToPaperStack(ItemStack stack, String itemData) {
        if (stack == null || stack.getType().isAir() || itemData == null || itemData.isBlank()) {
            return;
        }
        List<EnchantmentItemData.Entry> applied = EnchantmentItemData.enchantments(itemData);
        List<EnchantmentItemData.Entry> stored = EnchantmentItemData.storedEnchantments(itemData);
        if (stack.getType() == Material.ENCHANTED_BOOK && !applied.isEmpty()) {
            // Some clients/gateway stacks expose enchanted books with the regular ENCHANTMENTS
            // component instead of STORED_ENCHANTMENTS. Paper/Bukkit anvil logic expects books to
            // carry stored enchants, so normalize them here instead of creating an unsafe enchanted
            // book that later looks compatible with too many targets.
            List<EnchantmentItemData.Entry> merged = new ArrayList<>(stored);
            merged.addAll(applied);
            stored = merged;
            applied = List.of();
        }
        for (EnchantmentItemData.Entry entry : applied) {
            Enchantment enchantment = bukkitEnchantmentByKey(entry.key());
            if (enchantment != null) {
                try {
                    stack.addUnsafeEnchantment(enchantment, Math.max(1, entry.level()));
                } catch (Throwable ignored) {
                }
            }
        }
        if (!stored.isEmpty()) {
            ItemMeta meta = stack.getItemMeta();
            if (meta instanceof EnchantmentStorageMeta storageMeta) {
                for (EnchantmentItemData.Entry entry : stored) {
                    Enchantment enchantment = bukkitEnchantmentByKey(entry.key());
                    if (enchantment != null) {
                        try {
                            storageMeta.addStoredEnchant(enchantment, Math.max(1, entry.level()), true);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                stack.setItemMeta(storageMeta);
            }
        }
    }

    private static Enchantment bukkitEnchantmentByKey(String key) {
        String normalized = EnchantmentItemData.normalizeNamespacedKey(key);
        if (normalized == null) {
            return null;
        }
        try {
            Enchantment enchantment = Registry.ENCHANTMENT.get(NamespacedKey.fromString(normalized));
            if (enchantment != null) {
                return enchantment;
            }
        } catch (Throwable ignored) {
        }
        String stripped = normalized.startsWith("minecraft:") ? normalized.substring("minecraft:".length()) : normalized;
        try {
            return Enchantment.getByName(stripped.toUpperCase(Locale.ROOT));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void applyPotionDataToPaperStack(ItemStack stack, String itemData) {
        if (stack == null || stack.getType().isAir() || !isPotionMaterial(stack.getType())) {
            return;
        }
        String potionKey = PotionItemData.potionKey(itemData);
        if (potionKey == null || potionKey.isBlank() || PotionItemData.isUncraftablePotion(potionKey)) {
            return;
        }
        PotionType potionType = resolveBukkitPotionType(potionKey);
        if (potionType == null) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof PotionMeta potionMeta)) {
            return;
        }
        try {
            potionMeta.setBasePotionType(potionType);
            stack.setItemMeta(potionMeta);
            return;
        } catch (Throwable ignored) {
            // Fall through to the legacy PotionData path for older/forked APIs.
        }
        try {
            potionMeta.setBasePotionData(new PotionData(potionType));
            stack.setItemMeta(potionMeta);
        } catch (Throwable ignored) {
            // Keep the material if this Paper build changes potion metadata APIs. The structured
            // itemData still round-trips and can be interpreted by newer adapters.
        }
    }

    private static void applyArmorTrimDataToPaperStack(ItemStack stack, String itemData) {
        String patternKey = PotionItemData.normalizeNamespacedKey(ArmorTrimItemData.trimPatternKey(itemData));
        String materialKey = PotionItemData.normalizeNamespacedKey(ArmorTrimItemData.trimMaterialKey(itemData));
        if (patternKey == null || materialKey == null) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof ArmorMeta armorMeta)) {
            return;
        }
        TrimPattern pattern = resolveBukkitTrimPattern(patternKey);
        TrimMaterial material = resolveBukkitTrimMaterial(materialKey);
        if (pattern == null || material == null) {
            return;
        }
        try {
            armorMeta.setTrim(new ArmorTrim(material, pattern));
            stack.setItemMeta(armorMeta);
        } catch (Throwable ignored) {
        }
    }

    private static void applyBannerPatternDataToPaperStack(ItemStack stack, String itemData) {
        if (stack == null || stack.getType().isAir() || !stack.getType().name().endsWith("_BANNER")) {
            return;
        }
        List<BannerPatternItemData.Layer> layers = BannerPatternItemData.layers(itemData);
        if (layers.isEmpty()) {
            return;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof BannerMeta bannerMeta)) {
            return;
        }
        bannerMeta.setPatterns(new ArrayList<>());
        for (BannerPatternItemData.Layer layer : layers) {
            PatternType patternType = resolveBukkitBannerPattern(layer.patternKey());
            DyeColor color = resolveBukkitDyeColor(layer.colorKey());
            if (patternType != null && color != null) {
                bannerMeta.addPattern(new Pattern(color, patternType));
            }
        }
        stack.setItemMeta(bannerMeta);
    }

    private static DyeColor resolveBukkitDyeColor(String colorKey) {
        String normalized = BannerPatternItemData.normalizeColorKey(colorKey);
        if (normalized == null) {
            return null;
        }
        try {
            return DyeColor.valueOf(normalized.toUpperCase(Locale.ROOT));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static PatternType resolveBukkitBannerPattern(String patternKey) {
        String normalized = BannerPatternItemData.normalizeNamespacedKey(patternKey);
        String bare = BannerPatternItemData.withoutNamespace(normalized);
        if (bare == null || bare.isBlank()) {
            return null;
        }
        for (PatternType pattern : PatternType.values()) {
            if (pattern == null) {
                continue;
            }
            String key = paperBannerPatternKey(pattern);
            if (normalized.equalsIgnoreCase(key) || bare.equalsIgnoreCase(BannerPatternItemData.withoutNamespace(key))) {
                return pattern;
            }
        }
        return null;
    }

    private static String armorTrimDataFromPaperStack(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof ArmorMeta armorMeta)) {
            return null;
        }
        try {
            ArmorTrim trim = armorMeta.getTrim();
            if (trim == null || trim.getPattern() == null || trim.getMaterial() == null) {
                return null;
            }
            NamespacedKey patternKey = trim.getPattern().getKey();
            NamespacedKey materialKey = trim.getMaterial().getKey();
            if (patternKey == null || materialKey == null) {
                return null;
            }
            return ArmorTrimItemData.encodeTrim(patternKey.toString(), materialKey.toString());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static TrimPattern resolveBukkitTrimPattern(String key) {
        String normalized = PotionItemData.normalizeNamespacedKey(key);
        if (normalized == null) {
            return null;
        }
        try {
            return Registry.TRIM_PATTERN.get(NamespacedKey.fromString(normalized));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static TrimMaterial resolveBukkitTrimMaterial(String key) {
        String normalized = PotionItemData.normalizeNamespacedKey(key);
        if (normalized == null) {
            return null;
        }
        try {
            return Registry.TRIM_MATERIAL.get(NamespacedKey.fromString(normalized));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String potionKeyFromPaperStack(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (!(meta instanceof PotionMeta potionMeta)) {
            return null;
        }
        try {
            PotionType potionType = potionMeta.getBasePotionType();
            String key = potionTypeKey(potionType);
            if (key != null) {
                return key;
            }
        } catch (Throwable ignored) {
        }
        try {
            PotionData potionData = potionMeta.getBasePotionData();
            if (potionData != null) {
                return potionTypeKey(potionData.getType());
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static PotionType resolveBukkitPotionType(String potionKey) {
        String normalized = PotionItemData.normalizeNamespacedKey(potionKey);
        String bare = PotionItemData.withoutNamespace(normalized);
        if (bare == null || bare.isBlank() || PotionItemData.isUncraftablePotion(normalized)) {
            return null;
        }
        try {
            return PotionType.valueOf(bare.toUpperCase(Locale.ROOT));
        } catch (Throwable ignored) {
        }
        PotionType registryValue = resolveBukkitPotionTypeFromRegistry(bare);
        if (registryValue != null) {
            return registryValue;
        }
        for (PotionType value : PotionType.values()) {
            if (value == null) {
                continue;
            }
            if (bare.equalsIgnoreCase(value.name())) {
                return value;
            }
            String key = potionTypeKey(value);
            if (normalized != null && normalized.equalsIgnoreCase(key)) {
                return value;
            }
        }
        return null;
    }


    private static PotionType resolveBukkitPotionTypeFromRegistry(String bareKey) {
        if (bareKey == null || bareKey.isBlank()) {
            return null;
        }
        try {
            Class<?> namespacedKeyClass = Class.forName("org.bukkit.NamespacedKey");
            Object namespacedKey = namespacedKeyClass.getMethod("minecraft", String.class).invoke(null, bareKey.toLowerCase(Locale.ROOT));
            Object registry = Class.forName("org.bukkit.Registry").getField("POTION").get(null);
            Object value = registry.getClass().getMethod("get", namespacedKeyClass).invoke(registry, namespacedKey);
            if (value instanceof PotionType potionType) {
                return potionType;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> namespacedKeyClass = Class.forName("org.bukkit.NamespacedKey");
            Object namespacedKey = namespacedKeyClass.getMethod("minecraft", String.class).invoke(null, bareKey.toLowerCase(Locale.ROOT));
            Object value = PotionType.class.getMethod("getByKey", namespacedKeyClass).invoke(null, namespacedKey);
            if (value instanceof PotionType potionType) {
                return potionType;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String potionTypeKey(Object potionType) {
        if (potionType == null) {
            return null;
        }
        try {
            Object key = potionType.getClass().getMethod("getKey").invoke(potionType);
            if (key != null) {
                return PotionItemData.normalizeNamespacedKey(key.toString());
            }
        } catch (Throwable ignored) {
        }
        try {
            Object key = potionType.getClass().getMethod("key").invoke(potionType);
            if (key != null) {
                return PotionItemData.normalizeNamespacedKey(key.toString());
            }
        } catch (Throwable ignored) {
        }
        if (potionType instanceof Enum<?> enumValue) {
            return "minecraft:" + enumValue.name().toLowerCase(Locale.ROOT);
        }
        return PotionItemData.normalizeNamespacedKey(potionType.toString());
    }

    private static boolean isPotionMaterial(Material material) {
        return material == Material.POTION
                || material == Material.SPLASH_POTION
                || material == Material.LINGERING_POTION
                || material == Material.TIPPED_ARROW;
    }

    private static String structuredItemDataValue(String itemData, String key) {
        if (itemData == null || key == null) {
            return null;
        }
        String prefix = key + "=";
        for (String part : itemData.split(";")) {
            String trimmed = part.trim();
            if (trimmed.regionMatches(true, 0, prefix, 0, prefix.length())) {
                return trimmed.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    private static String normalizeNamespacedKey(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return normalized.contains(":") ? normalized : "minecraft:" + normalized;
    }


    public static boolean isPotionBottleItem(String key) {
        String value = safeLower(key);
        return value.equals("minecraft:potion")
                || value.equals("minecraft:splash_potion")
                || value.equals("minecraft:lingering_potion")
                || value.equals("minecraft:glass_bottle");
    }

    public static boolean isBrewingIngredientItem(String key) {
        String value = safeLower(key);
        return value.equals("minecraft:nether_wart")
                || value.equals("minecraft:redstone")
                || value.equals("minecraft:glowstone_dust")
                || value.equals("minecraft:gunpowder")
                || value.equals("minecraft:dragon_breath")
                || value.equals("minecraft:fermented_spider_eye")
                || value.equals("minecraft:sugar")
                || value.equals("minecraft:rabbit_foot")
                || value.equals("minecraft:glistering_melon_slice")
                || value.equals("minecraft:spider_eye")
                || value.equals("minecraft:pufferfish")
                || value.equals("minecraft:magma_cream")
                || value.equals("minecraft:golden_carrot")
                || value.equals("minecraft:blaze_powder")
                || value.equals("minecraft:ghast_tear")
                || value.equals("minecraft:turtle_helmet")
                || value.equals("minecraft:phantom_membrane")
                || value.equals("minecraft:stone")
                || value.equals("minecraft:slime_block")
                || value.equals("minecraft:cobweb")
                || value.equals("minecraft:breeze_rod");
    }

    public static boolean isMaterialKey(String key, Material material) {
        return material != null && safeLower(key).equals(material.getKey().toString().toLowerCase(Locale.ROOT));
    }

    public static String safeLower(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }

    public static String safeString(String value) {
        return value == null ? "" : value;
    }

    public static String encodeItemStack(ItemStack stack) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
            return null;
        }
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             BukkitObjectOutputStream out = new BukkitObjectOutputStream(bytes)) {
            out.writeObject(stack);
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (Exception ignored) {
            return null;
        }
    }

    private static ItemStack decodeItemStack(String data) {
        if (data == null || data.isBlank()) {
            return null;
        }
        try (ByteArrayInputStream bytes = new ByteArrayInputStream(Base64.getDecoder().decode(data));
             BukkitObjectInputStream in = new BukkitObjectInputStream(bytes)) {
            Object value = in.readObject();
            if (value instanceof ItemStack stack) {
                return stack;
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    public static String itemDisplayName(ItemStack stack) {
        if (stack == null || !stack.hasItemMeta()) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null || !meta.hasDisplayName()) {
            return null;
        }
        return meta.getDisplayName();
    }

    public static Material materialFromKeyOrNull(String key) {
        if (key == null || key.isBlank()) return null;
        String value = key.trim();
        Material material = Material.matchMaterial(value, false);
        if (material != null) return material;
        material = Material.matchMaterial(value, true);
        if (material != null) return material;
        String stripped = value.startsWith("minecraft:") ? value.substring("minecraft:".length()) : value;
        material = Material.matchMaterial(stripped, false);
        if (material != null) return material;
        material = Material.matchMaterial(stripped, true);
        if (material != null) return material;
        try {
            return Material.valueOf(stripped.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    public static EntityType entityTypeFromKey(String key) {
        if (key == null || key.isBlank()) return EntityType.PIG;
        if (isItemEntityType(key)) return itemEntityType();
        String stripped = key.startsWith("minecraft:") ? key.substring("minecraft:".length()) : key;
        try {
            return EntityType.valueOf(stripped.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return EntityType.PIG;
        }
    }

    public static boolean isItemEntityType(String key) {
        return "minecraft:item".equalsIgnoreCase(key) || "item".equalsIgnoreCase(key) || "dropped_item".equalsIgnoreCase(key);
    }

    public static EntityType itemEntityType() {
        try {
            return EntityType.valueOf("DROPPED_ITEM");
        } catch (IllegalArgumentException ignored) {
            try {
                return EntityType.valueOf("ITEM");
            } catch (IllegalArgumentException ignoredAgain) {
                return EntityType.PIG;
            }
        }
    }

    public static String materialKey(Material material) {
        return material.getKey().toString();
    }

}
