package com.quietreader.app;

/**
 * Pure mapping from book length to physical spine size. One normalized thickness drives every
 * context so the home cover and the shelf always agree on which book is thicker.
 */
final class SpineMetrics {
    static final float HOME_DEPTH_MIN_DP = 9f, HOME_DEPTH_MAX_DP = 27f;
    static final float SHELF_WIDTH_MIN_DP = 28f, SHELF_WIDTH_MAX_DP = 52f;
    /** Characters at which the curve starts to flatten, and where it saturates. */
    private static final double CHAR_SCALE = 6000d, CHAR_CEILING = 1500000d;
    private static final double LOG_SPAN = Math.log1p(CHAR_CEILING / CHAR_SCALE);

    private SpineMetrics() { }

    /** Monotonic, saturating 0..1 thickness; invalid (zero, negative) lengths give 0. */
    static float normalized(long chars) {
        if (chars <= 0) return 0f;
        double t = Math.log1p(Math.min((double) chars, CHAR_CEILING) / CHAR_SCALE) / LOG_SPAN;
        return clamp01((float) t);
    }

    /** Home cover spine depth in dp, 9..27. */
    static float homeDepthDp(float normalized) {
        return HOME_DEPTH_MIN_DP + (HOME_DEPTH_MAX_DP - HOME_DEPTH_MIN_DP) * clamp01(normalized);
    }

    /** Shelf front-face width in dp, 28..52. */
    static float shelfWidthDp(float normalized) {
        return SHELF_WIDTH_MIN_DP + (SHELF_WIDTH_MAX_DP - SHELF_WIDTH_MIN_DP) * clamp01(normalized);
    }

    private static float clamp01(float v) {
        if (Float.isNaN(v)) return 0f;
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }
}
