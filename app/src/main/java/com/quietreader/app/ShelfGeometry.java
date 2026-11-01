package com.quietreader.app;

/**
 * Pure shelf layout. Books sit on a one-dimensional "stop" axis: stop[i] is the cumulative distance
 * between book centres, so a scroll position equal to stop[i] puts book i's front-face centre at the
 * viewport centre. Drawing, hit testing, transition bounds and accessibility all read the same
 * silhouette from {@link #silhouette}.
 */
final class ShelfGeometry {
    static final float DEPTH_X = .66f, DEPTH_Y = -.30f;

    private float[] widths = new float[0], stops = new float[0];
    private int count;
    private float gap, depth;

    void set(float[] bookWidths, int n, float gapPx, float depthPx) {
        count = Math.max(0, n);
        if (widths.length < count) { widths = new float[count]; stops = new float[count]; }
        gap = gapPx; depth = depthPx;
        for (int i = 0; i < count; i++) {
            widths[i] = bookWidths[i];
            stops[i] = i == 0 ? 0f : stops[i - 1] + pitch(i - 1);
        }
    }

    int count() { return count; }
    float width(int i) { return widths[i]; }
    float stop(int i) { return stops[i]; }
    float maxScroll() { return count == 0 ? 0f : stops[count - 1]; }
    float depthX() { return depth * DEPTH_X; }
    float depthY() { return depth * DEPTH_Y; }

    /** Centre distance between book i and i + 1. */
    float pitch(int i) { return widths[i] * .5f + gap + widths[i + 1] * .5f; }

    float clamp(float scroll) { return Math.max(0f, Math.min(maxScroll(), scroll)); }

    /** Past either end the row gives a little, capped, instead of sliding away. */
    float rubber(float scroll, float limit) {
        float max = maxScroll();
        if (scroll < 0f) return -Math.min(limit, -scroll * .35f);
        if (scroll > max) return max + Math.min(limit, (scroll - max) * .35f);
        return scroll;
    }

    /** Index of the stop nearest to a scroll position; -1 for an empty shelf. */
    int nearest(float scroll) {
        if (count == 0) return -1;
        int lo = 0, hi = count - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (stops[mid] < scroll) lo = mid + 1; else hi = mid;
        }
        if (lo > 0 && Math.abs(stops[lo - 1] - scroll) <= Math.abs(stops[lo] - scroll)) lo--;
        return lo;
    }

    /** Distance to the neighbour on the side the scroll position lies, used to normalise the raise. */
    private float localPitch(int i, float scroll) {
        float d = scroll - stops[i];
        if (d > 0f && i + 1 < count) return stops[i + 1] - stops[i];
        if (d < 0f && i > 0) return stops[i] - stops[i - 1];
        if (i + 1 < count) return stops[i + 1] - stops[i];
        if (i > 0) return stops[i] - stops[i - 1];
        return widths[i] + gap;
    }

    /** Raise weight 0..1: linear falloff over the local pitch, then smoothstep. */
    float weight(int i, float scroll) {
        if (i < 0 || i >= count) return 0f;
        float pitch = Math.max(1f, localPitch(i, scroll));
        return smoothstep(Math.max(0f, Math.min(1f, 1f - Math.abs(scroll - stops[i]) / pitch)));
    }

    static float smoothstep(float t) { return t * t * (3f - 2f * t); }

    float frontCenterX(int i, float scroll, float viewCenter) { return viewCenter + stops[i] - scroll; }

    /**
     * Fills {@code out[0..11]} with the convex hexagonal silhouette of book i, lifted by {@code lift}:
     * front-bottom-left, front-bottom-right, back-bottom-right, back-top-right, back-top-left,
     * front-top-left. The front face is the rectangle (x0, top-lift)..(x1, bottom-lift).
     */
    void silhouette(int i, float scroll, float viewCenter, float top, float bottom, float lift, float[] out) {
        float cx = frontCenterX(i, scroll, viewCenter);
        float x0 = cx - widths[i] * .5f, x1 = cx + widths[i] * .5f;
        float dx = depthX(), dy = depthY();
        float t = top - lift, b = bottom - lift;
        out[0] = x0; out[1] = b;
        out[2] = x1; out[3] = b;
        out[4] = x1 + dx; out[5] = b + dy;
        out[6] = x1 + dx; out[7] = t + dy;
        out[8] = x0 + dx; out[9] = t + dy;
        out[10] = x0; out[11] = t;
    }

    /** Writes left, top, right, bottom of a silhouette into out[0..3]. */
    static void bounds(float[] poly, float[] out) {
        float l = poly[0], t = poly[1], r = poly[0], b = poly[1];
        for (int k = 2; k < 12; k += 2) {
            l = Math.min(l, poly[k]); r = Math.max(r, poly[k]);
            t = Math.min(t, poly[k + 1]); b = Math.max(b, poly[k + 1]);
        }
        out[0] = l; out[1] = t; out[2] = r; out[3] = b;
    }

    /** Point-in-convex-polygon test for a silhouette. */
    static boolean contains(float[] poly, float x, float y) {
        boolean pos = false, neg = false;
        for (int k = 0; k < 12; k += 2) {
            int n = (k + 2) % 12;
            float cross = (poly[n] - poly[k]) * (y - poly[k + 1]) - (poly[n + 1] - poly[k + 1]) * (x - poly[k]);
            if (cross > 0f) pos = true; else if (cross < 0f) neg = true;
            if (pos && neg) return false;
        }
        return true;
    }

    /** Short projection of a release velocity (finger px/s), clamped, snapped to the nearest stop. */
    int flingTarget(float scroll, float velocity, float maxVelocity, float seconds) {
        float v = Float.isNaN(velocity) ? 0f : Math.max(-maxVelocity, Math.min(maxVelocity, velocity));
        return nearest(clamp(scroll - v * seconds));
    }
}
