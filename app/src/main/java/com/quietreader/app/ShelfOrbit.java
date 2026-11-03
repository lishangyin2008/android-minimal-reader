package com.quietreader.app;

/**
 * Pure geometry for the shelf wheel. Lanes sit on a circle centered on the
 * viewport's bottom-right corner and pass through a stage reference point.
 * Offsets are relative to that reference point, in screen pixels (y down).
 */
public final class ShelfOrbit {
    private static final float GATHERED_STEP = 0.34f;
    private static final float DISPERSED_STEP = 1.48f;
    private static final float REFERENCE_FRACTION = 0.46f;
    private static final float SNAP_LOOKAHEAD_SECONDS = 0.14f;
    private static final float SNAP_MAX_LANES = 3f;

    private ShelfOrbit() {
    }

    /** Wraps any index (including negatives) into 0..count-1; count <= 0 gives 0. */
    public static int wrap(int index, int count) {
        if (count <= 0) {
            return 0;
        }
        int mod = index % count;
        return mod < 0 ? mod + count : mod;
    }

    /** Unbounded logical lane closest to position that is congruent to targetIndex. */
    public static float nearest(float position, int targetIndex, int count) {
        if (count <= 0) {
            return 0f;
        }
        float safe = finite(position) ? position : 0f;
        int target = wrap(targetIndex, count);
        double turns = Math.rint((safe - target) / (double) count);
        return (float) (target + turns * count);
    }

    /**
     * Logical lane to settle on, projecting position by velocity (lanes/sec)
     * over a short lookahead capped at SNAP_MAX_LANES.
     */
    public static int snap(float position, float velocity, int count) {
        if (count <= 1) {
            return 0;
        }
        float safePosition = finite(position) ? position : 0f;
        float safeVelocity = finite(velocity) ? velocity : 0f;
        float drift = clamp(safeVelocity * SNAP_LOOKAHEAD_SECONDS, -SNAP_MAX_LANES, SNAP_MAX_LANES);
        long lane = Math.round((double) safePosition + drift);
        // Keep the logical lane unwrapped: wrapping here would make a boundary fling reverse
        // through the entire group list. The host wraps only the selected group identity.
        return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, lane));
    }

    public static float offsetX(float relative, float spread, float width, float height) {
        return offset(relative, spread, width, height, true);
    }

    public static float offsetY(float relative, float spread, float width, float height) {
        return offset(relative, spread, width, height, false);
    }

    private static float offset(float relative, float spread, float width, float height, boolean horizontal) {
        if (!finite(relative) || !finite(spread) || !finite(width) || !finite(height)
                || width <= 0f || height <= 0f) {
            return 0f;
        }
        double mix = clamp(spread, 0f, 1f);
        double step = GATHERED_STEP + (DISPERSED_STEP - GATHERED_STEP) * mix;
        double dx = -(1.0 - REFERENCE_FRACTION) * width;
        double dy = -(1.0 - REFERENCE_FRACTION) * height;
        double radius = Math.hypot(dx, dy);
        double angle = Math.atan2(dy, dx) + relative * step;
        // Circle center is (width, height); reference sits at center + (dx, dy).
        double pointX = radius * Math.cos(angle);
        double pointY = radius * Math.sin(angle);
        return (float) (horizontal ? pointX - dx : pointY - dy);
    }

    private static boolean finite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
