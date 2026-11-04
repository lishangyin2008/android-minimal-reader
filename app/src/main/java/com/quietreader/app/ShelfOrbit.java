package com.quietreader.app;

/**
 * Pure geometry for the shelf wheel. Lanes sit on a circle centered on the
 * viewport's bottom-right corner and pass through a stage reference point.
 * Offsets are relative to that reference point, in screen pixels (y down).
 */
public final class ShelfOrbit {
    private static final float GATHERED_STEP = 0.78f;
    private static final float DISPERSED_STEP = 1.95f;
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
        // Settled cabins must report exact zero; trig residue (~1e-13) would fail the touch gate.
        if (relative == 0f) {
            return 0f;
        }
        double mix = clamp(spread, 0f, 1f);
        double step = GATHERED_STEP + (DISPERSED_STEP - GATHERED_STEP) * mix;
        double dx = -(1.0 - REFERENCE_FRACTION) * width;
        double dy = -(1.0 - REFERENCE_FRACTION) * height;
        double radius = Math.hypot(dx, dy);
        double sweep = relative * step;
        double arc = Math.max(-1.55, Math.min(1.55, sweep));
        double angle = Math.atan2(dy, dx) + arc;
        // Circle center is (width, height); reference sits at center + (dx, dy).
        double tail = sweep - arc;
        double pointX = radius * (Math.cos(angle) - tail * Math.sin(angle));
        double pointY = radius * (Math.sin(angle) + tail * Math.cos(angle));
        return (float) (horizontal ? pointX - dx : pointY - dy);
    }

    /**
     * Screen area a cabin may show, in the cabin's own pixels. A cabin view stays screen-sized and
     * fixed; its content is translated by (tx, ty) inside it, so the visible region is the screen
     * shifted back by that offset. Rows above {@code topInset} (screen y) belong to the host header
     * and are never part of it. Returns false when nothing of the cabin is on screen.
     */
    public static boolean visibleLocalRect(float tx, float ty, float width, float height,
                                           float topInset, float[] out) {
        if (!finite(tx) || !finite(ty) || !finite(width) || !finite(height) || !finite(topInset)
                || width <= 0f || height <= 0f || out == null || out.length < 4) {
            return false;
        }
        float top = Math.max(0f, topInset);
        out[0] = -tx;
        out[1] = top - ty;
        out[2] = width - tx;
        out[3] = height - ty;
        return out[2] > out[0] && out[3] > out[1];
    }

    /** Extra wave reach (fraction of the viewport width) a displaced cabin may expose per side. */
    private static final float CANDIDATE_OVERHANG = .5f;
    /** Scene may reach this fraction of the viewport beyond the cabin rectangle (cap + natural margin). */
    private static final float CULL_MARGIN = 1f;

    /** Upper bound (px) of the wave scene's extra horizontal reach on each side of the viewport. */
    public static float candidateOverhang(float extent) {
        return finite(extent) && extent > 0f ? extent * CANDIDATE_OVERHANG : 0f;
    }

    /**
     * True while any part of a cabin's scene (its rectangle grown by one viewport per side, which
     * contains the capped wave overhang and the model's own edge margin) can be on screen.
     */
    public static boolean sceneMayShow(float tx, float ty, float width, float height, float topInset) {
        if (!finite(tx) || !finite(ty) || !finite(width) || !finite(height)) return false;
        float mx = width * CULL_MARGIN, my = height * CULL_MARGIN;
        return tx - mx < width && tx + width + mx > 0f && ty - my < height && ty + height + my > topInset;
    }

    /**
     * Grid clip in the cabin's local pixels: the fixed screen band [headerBottom, gridBottom]
     * shifted back by the cabin offset, so it never moves with the cabin.
     */
    public static void gridClip(float tx, float ty, float width, float headerBottom, float gridBottom,
                                float[] out) {
        out[0] = -tx;
        out[1] = headerBottom - ty;
        out[2] = width - tx;
        out[3] = gridBottom - ty;
    }

    /** Row of height {@code rowHeight} at local {@code y} overlaps the local clip band. */
    public static boolean rowVisible(float y, float rowHeight, float clipTop, float clipBottom) {
        return y <= clipBottom && y + rowHeight >= clipTop;
    }

    private static boolean finite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
