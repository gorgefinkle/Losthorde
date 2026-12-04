package dev.deadstreets.core;

/** Admission policy: active horde members take priority over ordinary walker quota. */
public final class WalkerQuotaPolicy {
    private WalkerQuotaPolicy() {}

    /** Absolute corruption/overflow guard; ordinary configured limits remain lower. */
    public static final int ABSOLUTE_LIMIT = 100_000;

    public static boolean allowOrdinaryAdmission(int reserved, int configuredMaximum, boolean healthy) {
        return healthy && reserved >= 0 && reserved < configuredMaximum;
    }

    /**
     * Existing horde populations bypass the ordinary global cap so they can arrive.
     * Reservations are still durable, counted, tagged and released on death.
     */
    public static boolean allowHordeAdmission(int reserved, boolean healthy) {
        return healthy && reserved >= 0 && reserved < ABSOLUTE_LIMIT;
    }
}
