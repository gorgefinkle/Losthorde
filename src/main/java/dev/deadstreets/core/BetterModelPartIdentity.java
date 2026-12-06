package dev.deadstreets.core;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Stable BetterModel item identifiers for each model's actual Blockbench body parts.
 * BetterModel may obfuscate generated model JSON paths, but its item keys retain
 * the imported bone names. UV matching remains a fallback for fully obfuscated packs.
 */
public final class BetterModelPartIdentity {
    private static final Map<String, List<String>> PARTS_BY_MODEL = Map.of(
            "deadstreets_crawler", List.of(
                    "head", "torso", "arm_left", "arm_right",
                    "leg_left", "leg_right", "shirt_trim",
                    "bone_arm_left", "bone_arm_right", "bone_leg_left", "bone_leg_right"
            ),
            "deadstreets_hulk", List.of(
                    "head", "torso", "arm_left", "arm_right",
                    "leg_left", "leg_right", "shirt_trim", "shoe_left", "shoe_right"
            )
    );

    private BetterModelPartIdentity() {}

    public static Set<String> expectedItemIds() {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (Map.Entry<String, List<String>> model : PARTS_BY_MODEL.entrySet()) {
            for (String part : model.getValue()) ids.add(model.getKey() + "_" + part);
        }
        return Collections.unmodifiableSet(ids);
    }

    /** Returns the known part ID from a generated item resource path, or null if obfuscated. */
    public static String itemIdFromPath(String itemPath) {
        if (itemPath == null || !itemPath.endsWith(".json")) return null;
        int slash = itemPath.lastIndexOf('/');
        String file = itemPath.substring(slash + 1, itemPath.length() - 5);
        return expectedItemIds().contains(file) ? file : null;
    }

    /** The shared human-readable part suffix (for tests and diagnostics). */
    public static String partName(String itemId) {
        if (itemId == null || !expectedItemIds().contains(itemId)) return null;
        return itemId.substring(itemId.indexOf('_', "deadstreets_".length()) + 1);
    }
}
