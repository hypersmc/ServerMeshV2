package com.servermesh.gateway.inventory;

import com.servermesh.common.blockentity.BlockEntityItemSnapshot;
import com.servermesh.common.blockentity.ArmorTrimItemData;
import com.servermesh.common.blockentity.BannerPatternItemData;
import com.servermesh.common.blockentity.EnchantmentItemData;
import com.servermesh.common.blockentity.DurabilityItemData;
import com.servermesh.common.blockentity.PotionItemData;

import net.kyori.adventure.text.Component;
import net.minestom.server.component.DataComponents;
import net.minestom.server.item.ItemStack;
import net.minestom.server.item.Material;
import net.minestom.server.item.component.PotionContents;
import net.minestom.server.item.component.ArmorTrim;
import net.minestom.server.item.component.BannerPatterns;
import net.minestom.server.item.component.EnchantmentList;
import net.minestom.server.item.enchant.Enchantment;
import net.minestom.server.color.DyeColor;
import net.minestom.server.instance.block.banner.BannerPattern;
import net.minestom.server.item.armor.TrimMaterial;
import net.minestom.server.item.armor.TrimPattern;
import net.minestom.server.potion.PotionType;
import net.minestom.server.registry.Holder;
import net.minestom.server.registry.RegistryKey;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Locale;

/**
 * Converts potion item state between the ServerMesh item protocol and Minestom.
 *
 * Brewing stands exposed the problem with the old generic container path: the
 * material key alone is not enough. Water bottles, awkward potions, and
 * uncraftable potions are all minecraft:potion with different data components.
 * This bridge is the single gateway-side place that understands that structured
 * item data and applies it to client-visible ItemStacks.
 */
public final class GatewayPotionItemBridge {
    public ItemStack itemStackForSnapshot(BlockEntityItemSnapshot item, Material material) {
        ItemStack stack = ItemStack.of(material, Math.max(1, item.amount()));
        stack = applyStructuredItemData(stack, item.itemData());
        if (item.displayName() != null && !item.displayName().isBlank()) {
            try {
                stack = stack.withCustomName(Component.text(item.displayName()));
            } catch (Throwable ignored) {
                // Cosmetic only. Never fail container rendering because a custom name could not be
                // represented by this Minestom build.
            }
        }
        return stack;
    }

    public String structuredItemDataForGatewayStack(ItemStack stack,
                                                    BlockEntityItemSnapshot metadataSource,
                                                    String blockType,
                                                    int slot) {
        if (stack == null || stack.isAir() || stack.material() == null) {
            return null;
        }

        String data = null;
        if (isPotionItem(stack.material())) {
            String potion = potionContentKeyFromGatewayStack(stack);
            if ((potion == null || PotionItemData.isUncraftablePotion(potion)) && metadataSource != null) {
                potion = PotionItemData.potionKey(metadataSource.itemData());
            }
            if (BrewingStandRules.isBrewingStand(blockType) && BrewingStandRules.isBottleSlot(slot)
                    && (potion == null || PotionItemData.isUncraftablePotion(potion))) {
                // A plain/uncraftable potion in a brewing bottle slot is not useful vanilla state.
                // The player intent for a gateway-originated potion bottle here is a water bottle.
                potion = PotionItemData.WATER;
            }
            data = appendStructuredItemData(data, potion == null ? null : PotionItemData.encodePotion(potion));
        }

        String trim = armorTrimDataFromGatewayStack(stack);
        if ((trim == null || trim.isBlank()) && metadataSource != null && ArmorTrimItemData.hasTrim(metadataSource.itemData())) {
            trim = ArmorTrimItemData.encodeTrim(
                    ArmorTrimItemData.trimPatternKey(metadataSource.itemData()),
                    ArmorTrimItemData.trimMaterialKey(metadataSource.itemData()));
        }
        data = appendStructuredItemData(data, trim);

        String bannerPatterns = bannerPatternDataFromGatewayStack(stack);
        if ((bannerPatterns == null || bannerPatterns.isBlank()) && metadataSource != null && BannerPatternItemData.hasPatterns(metadataSource.itemData())) {
            bannerPatterns = BannerPatternItemData.encodeLayers(BannerPatternItemData.layers(metadataSource.itemData()));
        }
        data = appendStructuredItemData(data, bannerPatterns);

        String enchantments = enchantmentDataFromGatewayStack(stack);
        if ((enchantments == null || enchantments.isBlank()) && metadataSource != null && EnchantmentItemData.hasEnchantments(metadataSource.itemData())) {
            enchantments = EnchantmentItemData.encodeEnchantments(EnchantmentItemData.enchantments(metadataSource.itemData()));
        }
        data = appendStructuredItemData(data, enchantments);

        String storedEnchantments = storedEnchantmentDataFromGatewayStack(stack);
        if ((storedEnchantments == null || storedEnchantments.isBlank()) && metadataSource != null && EnchantmentItemData.hasStoredEnchantments(metadataSource.itemData())) {
            storedEnchantments = EnchantmentItemData.encodeStoredEnchantments(EnchantmentItemData.storedEnchantments(metadataSource.itemData()));
        }
        data = appendStructuredItemData(data, storedEnchantments);

        Integer damage = stack.get(DataComponents.DAMAGE);
        Integer maxDamage = stack.get(DataComponents.MAX_DAMAGE);
        if (damage != null) {
            data = appendStructuredItemData(data, DurabilityItemData.encode(damage, maxDamage == null ? -1 : maxDamage));
        } else if (metadataSource != null && DurabilityItemData.hasDamage(metadataSource.itemData())) {
            data = appendStructuredItemData(data, DurabilityItemData.encode(
                    DurabilityItemData.damage(metadataSource.itemData()),
                    DurabilityItemData.maxDamage(metadataSource.itemData())));
        }

        if (metadataSource != null && metadataSource.itemData() != null && metadataSource.itemData().contains("enchanted=true")) {
            data = appendStructuredItemData(data, "enchanted=true");
        }
        return data;
    }


    private String enchantmentDataFromGatewayStack(ItemStack stack) {
        try {
            EnchantmentList list = stack.get(DataComponents.ENCHANTMENTS);
            return enchantmentDataFromMinestomList(list, false);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String storedEnchantmentDataFromGatewayStack(ItemStack stack) {
        try {
            EnchantmentList list = stack.get(DataComponents.STORED_ENCHANTMENTS);
            return enchantmentDataFromMinestomList(list, true);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String enchantmentDataFromMinestomList(EnchantmentList list, boolean stored) {
        if (list == null || list.enchantments() == null || list.enchantments().isEmpty()) {
            return null;
        }
        List<EnchantmentItemData.Entry> entries = new ArrayList<>();
        for (Map.Entry<RegistryKey<Enchantment>, Integer> entry : list.enchantments().entrySet()) {
            if (entry == null || entry.getKey() == null) {
                continue;
            }
            String key = entry.getKey().key().asString();
            if (key != null) {
                entries.add(new EnchantmentItemData.Entry(key, entry.getValue() == null ? 1 : entry.getValue()));
            }
        }
        return stored
                ? EnchantmentItemData.encodeStoredEnchantments(entries)
                : EnchantmentItemData.encodeEnchantments(entries);
    }

    private String armorTrimDataFromGatewayStack(ItemStack stack) {
        try {
            ArmorTrim trim = stack.get(DataComponents.TRIM);
            if (trim == null || trim.material() == null || trim.pattern() == null) {
                return null;
            }
            String materialKey = holderKey(trim.material());
            String patternKey = holderKey(trim.pattern());
            return ArmorTrimItemData.encodeTrim(patternKey, materialKey);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String holderKey(Holder<?> holder) {
        if (holder == null || holder.asKey() == null || holder.asKey().key() == null) {
            return null;
        }
        return holder.asKey().key().asString();
    }

    private String bannerPatternDataFromGatewayStack(ItemStack stack) {
        try {
            BannerPatterns patterns = stack.get(DataComponents.BANNER_PATTERNS);
            if (patterns == null || patterns.layers() == null || patterns.layers().isEmpty()) {
                return null;
            }
            List<BannerPatternItemData.Layer> layers = new ArrayList<>();
            for (BannerPatterns.Layer layer : patterns.layers()) {
                if (layer == null || layer.pattern() == null || layer.color() == null) {
                    continue;
                }
                String patternKey = holderKey(layer.pattern());
                String colorKey = layer.color().name().toLowerCase(Locale.ROOT);
                if (patternKey != null && colorKey != null) {
                    layers.add(new BannerPatternItemData.Layer(patternKey, colorKey));
                }
            }
            return BannerPatternItemData.encodeLayers(layers);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String appendStructuredItemData(String current, String extra) {
        if (extra == null || extra.isBlank()) {
            return current;
        }
        if (current == null || current.isBlank()) {
            return extra;
        }
        return current + ";" + extra;
    }

    public ItemStack applyStructuredItemData(ItemStack stack, String itemData) {
        if (stack == null || stack.isAir() || stack.material() == null || itemData == null || itemData.isBlank()) {
            return stack;
        }
        ItemStack result = stack;
        if (isPotionItem(result.material())) {
            String potionKey = PotionItemData.potionKey(itemData);
            if (potionKey != null && !potionKey.isBlank() && !PotionItemData.isUncraftablePotion(potionKey)) {
                result = applyPotionContent(result, PotionItemData.normalizeNamespacedKey(potionKey));
            }
        }
        if (ArmorTrimItemData.hasTrim(itemData)) {
            result = applyArmorTrim(result,
                    ArmorTrimItemData.trimPatternKey(itemData),
                    ArmorTrimItemData.trimMaterialKey(itemData));
        }
        if (BannerPatternItemData.hasPatterns(itemData)) {
            result = applyBannerPatterns(result, itemData);
        }
        if (EnchantmentItemData.hasEnchantments(itemData)) {
            result = applyEnchantments(result, EnchantmentItemData.enchantments(itemData), false);
        }
        if (EnchantmentItemData.hasStoredEnchantments(itemData)) {
            result = applyEnchantments(result, EnchantmentItemData.storedEnchantments(itemData), true);
        }
        if (DurabilityItemData.hasDamage(itemData) && result.has(DataComponents.MAX_DAMAGE)) {
            try {
                int maxDamage = result.get(DataComponents.MAX_DAMAGE, Integer.MAX_VALUE);
                int damage = Math.max(0, Math.min(DurabilityItemData.damage(itemData), Math.max(0, maxDamage - 1)));
                result = result.with(DataComponents.DAMAGE, damage);
            } catch (Throwable ignored) {
            }
        }
        if (itemData.contains("enchanted=true")) {
            try {
                result = result.with(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
            } catch (Throwable ignored) {
            }
        }
        return result;
    }


    private ItemStack applyEnchantments(ItemStack stack, List<EnchantmentItemData.Entry> entries, boolean stored) {
        if (stack == null || stack.isAir() || entries == null || entries.isEmpty()) {
            return stack;
        }
        try {
            Map<RegistryKey<Enchantment>, Integer> enchantments = new LinkedHashMap<>();
            for (EnchantmentItemData.Entry entry : entries) {
                if (entry == null || entry.key() == null) {
                    continue;
                }
                enchantments.put(RegistryKey.unsafeOf(entry.key()), Math.max(1, entry.level()));
            }
            if (enchantments.isEmpty()) {
                return stack;
            }
            EnchantmentList list = new EnchantmentList(enchantments);
            return stored
                    ? stack.with(DataComponents.STORED_ENCHANTMENTS, list)
                    : stack.with(DataComponents.ENCHANTMENTS, list);
        } catch (Throwable ignored) {
            return stack;
        }
    }



    private ItemStack applyBannerPatterns(ItemStack stack, String itemData) {
        if (stack == null || stack.isAir() || itemData == null || itemData.isBlank()) {
            return stack;
        }
        List<BannerPatternItemData.Layer> encodedLayers = BannerPatternItemData.layers(itemData);
        if (encodedLayers.isEmpty()) {
            return stack;
        }
        try {
            List<BannerPatterns.Layer> layers = new ArrayList<>();
            for (BannerPatternItemData.Layer encoded : encodedLayers) {
                DyeColor color = dyeColor(encoded.colorKey());
                if (color == null || encoded.patternKey() == null) {
                    continue;
                }
                layers.add(new BannerPatterns.Layer(bannerPatternHolder(encoded.patternKey()), color));
            }
            if (layers.isEmpty()) {
                return stack;
            }
            return stack.with(DataComponents.BANNER_PATTERNS, new BannerPatterns(layers));
        } catch (Throwable ignored) {
            return stack;
        }
    }

    private DyeColor dyeColor(String colorKey) {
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

    @SuppressWarnings("unchecked")
    private Holder<BannerPattern> bannerPatternHolder(String key) {
        return (Holder<BannerPattern>) (Holder<?>) RegistryKey.unsafeOf(BannerPatternItemData.normalizeNamespacedKey(key));
    }

    private ItemStack applyArmorTrim(ItemStack stack, String patternKey, String materialKey) {
        String pattern = PotionItemData.normalizeNamespacedKey(patternKey);
        String material = PotionItemData.normalizeNamespacedKey(materialKey);
        if (stack == null || stack.isAir() || pattern == null || material == null) {
            return stack;
        }
        try {
            return stack.with(DataComponents.TRIM, new ArmorTrim(trimMaterialHolder(material), trimPatternHolder(pattern)));
        } catch (Throwable ignored) {
            return stack;
        }
    }

    @SuppressWarnings("unchecked")
    private Holder<TrimMaterial> trimMaterialHolder(String key) {
        return (Holder<TrimMaterial>) (Holder<?>) RegistryKey.unsafeOf(key);
    }

    @SuppressWarnings("unchecked")
    private Holder<TrimPattern> trimPatternHolder(String key) {
        return (Holder<TrimPattern>) (Holder<?>) RegistryKey.unsafeOf(key);
    }

    public boolean isPotionItem(Material material) {
        if (material == null) {
            return false;
        }
        String key = material.key().asString();
        return "minecraft:potion".equals(key)
                || "minecraft:splash_potion".equals(key)
                || "minecraft:lingering_potion".equals(key)
                || "minecraft:tipped_arrow".equals(key);
    }

    private ItemStack applyPotionContent(ItemStack stack, String potionKey) {
        PotionType potionType = resolveMinestomPotionType(potionKey);
        if (potionType == null) {
            return stack;
        }
        return stack.with(DataComponents.POTION_CONTENTS, new PotionContents(potionType));
    }

    private String potionContentKeyFromGatewayStack(ItemStack stack) {
        try {
            PotionContents potionContents = stack.get(DataComponents.POTION_CONTENTS);
            if (potionContents == null || potionContents.potion() == null) {
                return null;
            }
            return potionTypeKey(potionContents.potion());
        } catch (Throwable ignored) {
            return null;
        }
    }

    private PotionType resolveMinestomPotionType(String potionKey) {
        String normalized = PotionItemData.normalizeNamespacedKey(potionKey);
        if (normalized == null || PotionItemData.isUncraftablePotion(normalized)) {
            return null;
        }
        PotionType byKey = PotionType.fromKey(normalized);
        if (byKey != null) {
            return byKey;
        }
        String bare = PotionItemData.withoutNamespace(normalized);
        for (PotionType value : PotionType.values()) {
            if (value == null) {
                continue;
            }
            String key = potionTypeKey(value);
            if (normalized.equalsIgnoreCase(key)) {
                return value;
            }
            if (bare != null && bare.equalsIgnoreCase(PotionItemData.withoutNamespace(key))) {
                return value;
            }
        }
        return null;
    }

    private String potionTypeKey(PotionType potionType) {
        if (potionType == null || potionType.key() == null) {
            return null;
        }
        return PotionItemData.normalizeNamespacedKey(potionType.key().asString().toLowerCase(Locale.ROOT));
    }
}
