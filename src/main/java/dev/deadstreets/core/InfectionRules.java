package dev.deadstreets.core;

/** Pure infection chance selection and roll logic; percentages are expressed from 0 to 100. */
public final class InfectionRules {
    public enum Profile { ORDINARY, MANAGED, DROWNED, HUSK, HORDE, CRAWLER }

    public record Chances(double ordinary, double managed, double drowned,
                          double husk, double horde, double crawler) {
        public Chances {
            validate(ordinary, "ordinary");
            validate(managed, "managed");
            validate(drowned, "drowned");
            validate(husk, "husk");
            validate(horde, "horde");
            validate(crawler, "crawler");
        }
        private static void validate(double value, String name) {
            if (!Double.isFinite(value) || value < 0.0 || value > 100.0)
                throw new IllegalArgumentException(name + " infection chance must be 0..100 percent");
        }
    }

    private InfectionRules() {}

    public static double chancePercent(Profile profile, Chances chances) {
        return switch (profile) {
            case ORDINARY -> chances.ordinary();
            case MANAGED -> chances.managed();
            case DROWNED -> chances.drowned();
            case HUSK -> chances.husk();
            case HORDE -> chances.horde();
            case CRAWLER -> chances.crawler();
        };
    }

    /** rollPercent must be in [0,100); equality with the chance is a failure. */
    public static boolean rollSucceeds(double chancePercent, double rollPercent) {
        if (!Double.isFinite(chancePercent) || chancePercent < 0.0 || chancePercent > 100.0)
            throw new IllegalArgumentException("chancePercent must be 0..100");
        if (!Double.isFinite(rollPercent) || rollPercent < 0.0 || rollPercent >= 100.0)
            throw new IllegalArgumentException("rollPercent must be in [0,100)");
        return rollPercent < chancePercent;
    }
}
