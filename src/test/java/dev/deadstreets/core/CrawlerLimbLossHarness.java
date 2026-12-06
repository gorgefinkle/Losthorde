package dev.deadstreets.core;

/** Independent speed/attack consequences for all 16 Crawler limb configurations. */
public final class CrawlerLimbLossHarness {
    private static int checks;
    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError("Crawler limb-loss policy failed: " + message);
    }
    public static void main(String[] args) {
        java.util.Set<Integer> masks = new java.util.HashSet<>();
        for (int mask = 0; mask <= CrawlerLimbLoss.ALL; mask++)
            check(masks.add(CrawlerLimbLoss.sanitize(mask)), "all 16 limb configurations are unique");
        check(masks.size() == 16, "all 16 possible combinations are represented");
        check(CrawlerLimbLoss.movementSpeed(0.20, 0, 0.72) == 0.20, "intact movement speed is unchanged");
        check(Math.abs(CrawlerLimbLoss.movementSpeed(0.20, CrawlerLimbLoss.ARM_LEFT, 0.72) - 0.20) < 1e-9,
                "missing an arm does not reduce speed");
        check(Math.abs(CrawlerLimbLoss.movementSpeed(0.20, CrawlerLimbLoss.LEG_LEFT, 0.72) - 0.144) < 1e-9,
                "one missing leg reduces speed by 28 percent");
        check(Math.abs(CrawlerLimbLoss.movementSpeed(0.20, CrawlerLimbLoss.LEG_LEFT | CrawlerLimbLoss.LEG_RIGHT, 0.72) - 0.10368) < 1e-9,
                "two missing legs apply slowdown twice");
        check(Math.abs(CrawlerLimbLoss.attackDamage(5.0, CrawlerLimbLoss.LEG_LEFT, 0.65) - 5.0) < 1e-9,
                "missing a leg does not reduce attack damage");
        check(Math.abs(CrawlerLimbLoss.attackDamage(5.0, CrawlerLimbLoss.ARM_LEFT, 0.65) - 3.25) < 1e-9,
                "one missing arm reduces attack damage by 35 percent");
        check(Math.abs(CrawlerLimbLoss.attackDamage(5.0, CrawlerLimbLoss.ARM_LEFT | CrawlerLimbLoss.ARM_RIGHT, 0.65) - 2.1125) < 1e-9,
                "two missing arms apply damage penalty twice");
        check(CrawlerLimbLoss.sanitize(31) == CrawlerLimbLoss.ALL, "unknown mask bits are discarded");
        check(CrawlerLimbLoss.description(0).equals("intact"), "intact variant has a stable description");
        check(CrawlerLimbLoss.description(CrawlerLimbLoss.ARM_LEFT | CrawlerLimbLoss.LEG_RIGHT)
                .equals("missing left arm, right leg"), "variant labels name the correct detached limbs");
        System.out.println("CrawlerLimbLossHarness: " + checks + " checks passed");
    }
}
