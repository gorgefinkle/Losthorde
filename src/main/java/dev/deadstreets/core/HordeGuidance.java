package dev.deadstreets.core;

/**
 * Pure calculations for the per-player horde guidance BossBar.
 * Sectors are relative to the player's facing, so the highlighted tick tells
 * the player which way to turn without needing to know world compass bearings.
 */
public final class HordeGuidance {
    private static final String[] SECTORS = {"F", "FL", "L", "BL", "B", "BR", "R", "FR"};

    private HordeGuidance() {}

    /**
     * Returns the eight-way sector from the player's facing toward a target.
     * Bukkit yaw 0 faces south (+Z), and positive yaw turns toward west (-X).
     * Returns -1 for a zero-length or non-finite target vector.
     */
    public static int relativeSector(double playerYawDegrees, double deltaX, double deltaZ) {
        if (!Double.isFinite(playerYawDegrees) || !Double.isFinite(deltaX)
                || !Double.isFinite(deltaZ) || (deltaX == 0.0 && deltaZ == 0.0)) {
            return -1;
        }
        double targetYaw = Math.toDegrees(Math.atan2(-deltaX, deltaZ));
        double relative = targetYaw - playerYawDegrees;
        relative = ((relative + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        int sector = (int) Math.floor((relative + 22.5) / 45.0);
        return Math.floorMod(sector, SECTORS.length);
    }

    public static String sectorLabel(int sector) {
        return sector < 0 || sector >= SECTORS.length ? "?" : SECTORS[sector];
    }

    /**
     * BossBar progress is empty at the outer tracking radius and fills as the
     * horde closes in. Invalid input safely produces an empty bar.
     */
    public static double distanceProgress(double distance, double trackingRange) {
        if (!Double.isFinite(distance) || !Double.isFinite(trackingRange)
                || distance < 0.0 || trackingRange <= 0.0) return 0.0;
        return Math.max(0.0, Math.min(1.0, 1.0 - distance / trackingRange));
    }
}
