package dev.deadstreets.core;

/** Stable item-key identity and obfuscated-model fallback probes. */
public final class BetterModelPartIdentityHarness {
    private static int checks;
    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError("BetterModel identity probe failed: " + message);
    }
    public static void main(String[] args) {
        var ids = BetterModelPartIdentity.expectedItemIds();
        check(ids.size() == 18, "there are 18 stable model-part item IDs");
        check(ids.contains("deadstreets_crawler_shoe_left"), "Crawler shoe ID is present");
        check(ids.contains("deadstreets_hulk_shoe_left"), "Hulk shoe ID is present");
        check(BetterModelPartIdentity.itemIdFromPath(
                "assets/bettermodel/items/c/deadstreets_crawler_shoe_left.json")
                .equals("deadstreets_crawler_shoe_left"), "named item path is recognized");
        check(BetterModelPartIdentity.itemIdFromPath("assets/bettermodel/items/c/a.json") == null,
                "fully obfuscated item names use UV fallback");
        check(BetterModelPartIdentity.partName("deadstreets_hulk_shirt_trim").equals("shirt_trim"),
                "part suffix is preserved");
        check(BetterModelPartIdentity.itemIdFromPath("assets/bettermodel/models/c/a.json") == null,
                "a model path is never mistaken for an item identity");
        System.out.println("BetterModelPartIdentityHarness: " + checks + " checks passed");
    }
}
