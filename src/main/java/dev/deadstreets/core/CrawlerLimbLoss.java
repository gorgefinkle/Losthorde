package dev.deadstreets.core;

/** Per-Crawler missing-limb masks and their independent gameplay penalties. */
public final class CrawlerLimbLoss {
    public static final int ARM_LEFT = 1;
    public static final int ARM_RIGHT = 1 << 1;
    public static final int LEG_LEFT = 1 << 2;
    public static final int LEG_RIGHT = 1 << 3;
    public static final int ALL = ARM_LEFT | ARM_RIGHT | LEG_LEFT | LEG_RIGHT;

    private CrawlerLimbLoss() {}
    public static int sanitize(int mask) { return mask & ALL; }
    public static int missingArms(int mask) { return Integer.bitCount(sanitize(mask) & (ARM_LEFT | ARM_RIGHT)); }
    public static int missingLegs(int mask) { return Integer.bitCount(sanitize(mask) & (LEG_LEFT | LEG_RIGHT)); }

    public static double movementSpeed(double base, int mask, double perMissingLeg) {
        return Math.max(0.02, base * Math.pow(multiplier(perMissingLeg), missingLegs(mask)));
    }
    public static double attackDamage(double base, int mask, double perMissingArm) {
        return Math.max(0.5, base * Math.pow(multiplier(perMissingArm), missingArms(mask)));
    }
    public static String description(int mask) {
        int clean = sanitize(mask);
        if (clean == 0) return "intact";
        StringBuilder value = new StringBuilder("missing ");
        append(value, clean, ARM_LEFT, "left arm");
        append(value, clean, ARM_RIGHT, "right arm");
        append(value, clean, LEG_LEFT, "left leg");
        append(value, clean, LEG_RIGHT, "right leg");
        return value.toString();
    }
    private static void append(StringBuilder out, int mask, int bit, String label) {
        if ((mask & bit) == 0) return;
        if (out.length() > "missing ".length()) out.append(", ");
        out.append(label);
    }
    private static double multiplier(double value) {
        if (!Double.isFinite(value)) return 1.0;
        return Math.max(0.1, Math.min(1.0, value));
    }
}
