package dev.deadstreets.core;

/**
 * Policy for turning an already-existing virtual migration into physical zombies.
 * The horde was created at a safe, unobserved distance. Once it reaches the player's
 * arrival boundary, it must materialize in already-loaded chunks even when those
 * chunks are visible. Visibility is deliberately not an admission condition here.
 */
public final class HordeArrivalPolicy {
    private HordeArrivalPolicy() {}
    public static final double MATERIALIZATION_NEAR_PLAYER = 1024.0;
    public static final double STEERING_NEAR_PLAYER = 1024.0;

    /**
     * Chunk visibility is intentionally absent. A loaded chunk may be visible to the
     * player: this is an existing horde arriving, not a new ambient spawn.
     */
    public static boolean eligibleMaterialization(double nearestPlayerDistance,
                                                  boolean chunkAlreadyLoaded,
                                                  boolean atArrivalBoundary) {
        return Double.isFinite(nearestPlayerDistance)
                && nearestPlayerDistance >= 0
                && nearestPlayerDistance <= MATERIALIZATION_NEAR_PLAYER
                && chunkAlreadyLoaded
                && atArrivalBoundary;
    }

    /** Keep the virtual anchor outside the current observation envelope. */
    public static boolean advanceVirtual(boolean nextPositionProtected) {
        return !nextPositionProtected;
    }

    public static boolean steerPhysical(double nearestPlayerDistance) {
        return Double.isFinite(nearestPlayerDistance)
                && nearestPlayerDistance >= 0
                && nearestPlayerDistance <= STEERING_NEAR_PLAYER;
    }
}
