package dev.deadstreets.core;

/** Pure rules for selecting special Poppers and their small-spider offspring. */
public final class PopperRules {
    private PopperRules() {}

    public static boolean spawnSucceeds(double chancePercent, double rollPercent) {
        if (!Double.isFinite(chancePercent) || chancePercent < 0.0 || chancePercent > 100.0)
            throw new IllegalArgumentException("chancePercent must be between 0 and 100");
        if (!Double.isFinite(rollPercent) || rollPercent < 0.0 || rollPercent >= 100.0)
            throw new IllegalArgumentException("rollPercent must be in [0, 100)");
        return rollPercent < chancePercent;
    }

    /** rollOffset is a uniformly generated integer from zero through max-min, inclusive. */
    public static int spiderCount(int minimum, int maximum, int rollOffset) {
        if (minimum < 0 || maximum > 4 || minimum > maximum)
            throw new IllegalArgumentException("spider count bounds must satisfy 0 <= min <= max <= 4");
        if (rollOffset < 0 || rollOffset > maximum - minimum)
            throw new IllegalArgumentException("rollOffset is outside the configured range");
        return minimum + rollOffset;
    }
}
