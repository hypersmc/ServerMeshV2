package com.servermesh.common.blockentity;

/**
 * ServerMesh-owned structured item data for smithing armor trims.
 *
 * A trimmed armor item is the same material as the untrimmed armor piece. The
 * visible trim lives in item component/meta data, so the mesh must carry the
 * pattern/material explicitly instead of relying on the material key alone.
 */
public final class ArmorTrimItemData {
    public static final String TRIM_PATTERN_FIELD = "trim_pattern";
    public static final String TRIM_MATERIAL_FIELD = "trim_material";

    private ArmorTrimItemData() {
    }

    public static String encodeTrim(String patternKey, String materialKey) {
        String pattern = PotionItemData.normalizeNamespacedKey(patternKey);
        String material = PotionItemData.normalizeNamespacedKey(materialKey);
        if (pattern == null || material == null) {
            return null;
        }
        return TRIM_PATTERN_FIELD + "=" + pattern + ";" + TRIM_MATERIAL_FIELD + "=" + material;
    }

    public static String trimPatternKey(String itemData) {
        return PotionItemData.fieldValue(itemData, TRIM_PATTERN_FIELD);
    }

    public static String trimMaterialKey(String itemData) {
        return PotionItemData.fieldValue(itemData, TRIM_MATERIAL_FIELD);
    }

    public static boolean hasTrim(String itemData) {
        return PotionItemData.normalizeNamespacedKey(trimPatternKey(itemData)) != null
                && PotionItemData.normalizeNamespacedKey(trimMaterialKey(itemData)) != null;
    }
}
