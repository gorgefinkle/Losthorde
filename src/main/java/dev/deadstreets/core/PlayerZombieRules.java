package dev.deadstreets.core;

/** Pure probability rules for choosing the shape of a zombie-reanimated player. */
public final class PlayerZombieRules {
    private PlayerZombieRules() {}

    public enum Variant {
        NORMAL("normal", "deadstreets_player_zombie"),
        CRAWLER("crawler", "deadstreets_player_crawler"),
        HULK("hulk", "deadstreets_player_hulk"),
        POPPER("popper", "deadstreets_player_popper");

        private final String key;
        private final String modelId;
        Variant(String key, String modelId) { this.key = key; this.modelId = modelId; }
        public String key() { return key; }
        public String modelId() { return modelId; }
        public static Variant parse(String value) {
            if (value == null) return null;
            for (Variant variant : values()) if (variant.key.equalsIgnoreCase(value)) return variant;
            return null;
        }
    }

    public record Chances(double crawler, double hulk, double popper) {
        public static final Chances DEFAULT = new Chances(45.0, 5.0, 15.0);
        public Chances {
            validate(crawler, "crawler");
            validate(hulk, "hulk");
            validate(popper, "popper");
            if (crawler + hulk + popper > 100.0)
                throw new IllegalArgumentException("special variant chances must total 100 percent or less");
        }
    }

    public static Variant choose(Chances chances, double rollPercent) {
        if (chances == null) throw new IllegalArgumentException("chances are required");
        if (!Double.isFinite(rollPercent) || rollPercent < 0.0 || rollPercent >= 100.0)
            throw new IllegalArgumentException("rollPercent must be in [0, 100)");
        if (rollPercent < chances.crawler()) return Variant.CRAWLER;
        rollPercent -= chances.crawler();
        if (rollPercent < chances.hulk()) return Variant.HULK;
        rollPercent -= chances.hulk();
        if (rollPercent < chances.popper()) return Variant.POPPER;
        return Variant.NORMAL;
    }

    private static void validate(double value, String name) {
        if (!Double.isFinite(value) || value < 0.0 || value > 100.0)
            throw new IllegalArgumentException(name + " chance must be between 0 and 100");
    }
}
