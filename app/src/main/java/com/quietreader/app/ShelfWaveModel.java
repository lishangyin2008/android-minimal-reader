package com.quietreader.app;

/**
 * Pure-Java port of the reference project's shelf wave math. No Android types: every length is a
 * float in px, and the dp constants are scaled by the density handed to {@link #configure}.
 *
 * <p>Sources (reference checkout, read-only):
 * <ul>
 *   <li>{@code archive_shelf_geometry.dart} — all constants and static formulas (whole file).</li>
 *   <li>{@code archive_wave.dart} {@code _WavePose} (lines 1156–1269) — focus, weight, edgeSlots,
 *       railY wrapper.</li>
 *   <li>{@code archive_wave.dart} {@code ArchiveShelfSceneRender.performLayout} (1456–1470) —
 *       row start = viewport/2 − footprint/2 + pullDepth.</li>
 * </ul>
 *
 * <p>Two deliberate alignments, both documented next to the code:
 * <ul>
 *   <li>{@link #depthX()}/{@link #depthY()} are the Dart <b>scalar</b> constants (.66 / −.30); the px
 *       depth vector is {@code cover()*depthX()}, {@code cover()*depthY()}. That is the only reading
 *       under which the reference {@code footprint = spine + cover*depthX} and
 *       {@code baseY = -cover*depthY + ...} formulas stay dimensionally correct.</li>
 *   <li>The reference clamps the shelf width to {@code ArchiveShelfGeometry.maxViewportWidth}
 *       (520 dp) in its parent before configuring the pose; this model records the viewport it is
 *       given (contract: "记录视口"). Pass an already-clamped width to the getter family if the
 *       caller reproduces that constraint.</li>
 * </ul>
 */
final class ShelfWaveModel {
    // ref: archive_shelf_geometry.dart:8  depthX = .66, depthY = -.30, rowStep = 2.5
    static final float DEPTH_X = .66f;
    static final float DEPTH_Y = -.30f;
    static final float ROW_STEP = 2.5f;

    // ref: archive_shelf_geometry.dart:9-11  spineFor/coverFor clamps and pitch gap
    private static final float SPINE_FRACTION = .043f, SPINE_MIN_DP = 14f, SPINE_MAX_DP = 18f;
    private static final float PITCH_GAP_DP = 11f;
    private static final float COVER_FRACTION = .32f, COVER_MIN_DP = 100f, COVER_MAX_DP = 128f;

    // ref: archive_shelf_geometry.dart:13-18  footprint/pullDistance/baseY/rowHeight
    private static final float PULL_FRACTION = .84f;
    private static final float BASE_HEIGHT_FRACTION = .60f, BASE_PAD_DP = 12f, ROW_TAIL_DP = 60f;
    private static final float BODY_RATIO = 166f / 118f, BODY_PAD_DP = 20f, BODY_TAIL_DP = 54f;

    // ref: archive_shelf_geometry.dart:19-22  railY(d) = d*2.5 + d*d*.45, d clamped to ±7
    private static final float RAIL_LIMIT = 7f, RAIL_CURVE = .45f;

    // ref: archive_wave.dart:1222  _WavePose.radius = 1.48
    static final float WEIGHT_RADIUS = 1.48f;

    private int count;
    private float density = 1f;
    private float viewportWidth, viewportHeight;
    private float viewportWidthDp;
    /** Continuous focus lane (ref: _WavePose.logicalFocus). */
    private float logicalFocus;
    private float selectionLift = 1f;

    void setSelectionLift(float value) { selectionLift = Math.max(0f, Math.min(1f, value)); }

    /** Records the viewport and the px-per-dp factor used by every dp constant below. */
    void configure(int count, float widthPx, float heightPx, float densityPx) {
        this.count = Math.max(0, count);
        this.density = densityPx > 0 ? densityPx : 1f;
        this.viewportWidth = widthPx;
        this.viewportHeight = heightPx;
        this.viewportWidthDp = widthPx / this.density;
        this.logicalFocus = clampFocus(logicalFocus);
    }

    int count() { return count; }

    float viewportWidth() { return viewportWidth; }

    float viewportHeight() { return viewportHeight; }

    /** ref: archive_shelf_geometry.dart:9  spineFor = (width*.043).clamp(14, 18). */
    float spine() {
        float value = viewportWidthDp * SPINE_FRACTION;
        if (value < SPINE_MIN_DP) value = SPINE_MIN_DP;
        else if (value > SPINE_MAX_DP) value = SPINE_MAX_DP;
        return value * density;
    }

    /** ref: archive_shelf_geometry.dart:10  pitchFor = spineFor + 11. */
    float pitch() { return spine() + PITCH_GAP_DP * density; }

    /** ref: archive_shelf_geometry.dart:11  coverFor = (width*.32).clamp(100, 128). */
    float cover() {
        float value = viewportWidthDp * COVER_FRACTION;
        if (value < COVER_MIN_DP) value = COVER_MIN_DP;
        else if (value > COVER_MAX_DP) value = COVER_MAX_DP;
        return value * density;
    }

    /** ref: archive_shelf_geometry.dart:12  bodyHeight = (cover-20)*166/118 + 54. */
    float bodyHeight() {
        return (cover() - BODY_PAD_DP * density) * BODY_RATIO + BODY_TAIL_DP * density;
    }

    /** ref: archive_shelf_geometry.dart:13 / archive_wave.dart:1459-1462  spine + cover*depthX. */
    float footprint() { return spine() + cover() * DEPTH_X; }

    /** ref: archive_shelf_geometry.dart:14  pullDistance = cover*.84. */
    float pullDistance() { return cover() * PULL_FRACTION; }

    /** ref: archive_shelf_geometry.dart:8  scalar depth multiplier; px vector = cover()*depthX(). */
    float depthX() { return DEPTH_X; }

    /** ref: archive_shelf_geometry.dart:8  scalar depth multiplier; px vector = cover()*depthY(). */
    float depthY() { return DEPTH_Y; }

    /** ref: archive_shelf_geometry.dart:15-16  baseY = -cover*depthY + height*.60 + 12, height=bodyHeight. */
    float baseY() { return -cover() * DEPTH_Y + bodyHeight() * BASE_HEIGHT_FRACTION + BASE_PAD_DP * density; }

    /** ref: archive_shelf_geometry.dart:17-18  rowHeight = baseY + bodyHeight + 60. */
    float rowHeight() { return baseY() + bodyHeight() + ROW_TAIL_DP * density; }

    /** ref: archive_shelf_geometry.dart:19-22  railY(d) with d clamped to ±7 (dp → px). */
    float railY(float distanceFromFocus) {
        float d = Math.max(-RAIL_LIMIT, Math.min(RAIL_LIMIT, distanceFromFocus));
        return (d * ROW_STEP + d * d * RAIL_CURVE) * density;
    }

    /** ref: archive_wave.dart:1248-1255  move(): no repeatFill, so focus stays inside 0..count-1. */
    void move(float focusIndex) { logicalFocus = clampFocus(focusIndex); }

    /** ref: archive_wave.dart:1204-1208  focus (repeatFill=false). */
    float focus() { return count < 2 ? 0f : logicalFocus; }

    /**
     * ref: archive_wave.dart:1261-1268  weight = cos(d/1.48*π/2)², 0 once the distance reaches 1.48.
     */
    float weight(int index) {
        float distance = Math.abs(index - focus());
        if (distance >= WEIGHT_RADIUS) return 0f;
        float value = (float) Math.cos(distance / WEIGHT_RADIUS * Math.PI / 2);
        return value * value * selectionLift;
    }

    /**
     * ref: archive_wave.dart:1232-1246  _WavePose.configure:
     * ceil((width/2 + footprint + pullDistance*depthX) / pitch) + 2.
     */
    int edgeSlots() {
        float p = pitch();
        if (p <= 0) return 0;
        float reach = viewportWidth * .5f + footprint() + pullDistance() * DEPTH_X;
        return (int) Math.ceil(reach / p) + 2;
    }

    /** Extra slots needed on one side for {@code exposedPx} of clip beyond the viewport, capped. */
    int overhangSlots(float exposedPx) {
        float p = pitch();
        if (!(p > 0f) || !(exposedPx > 0f)) return 0;
        float capped = Math.min(exposedPx, ShelfOrbit.candidateOverhang(viewportWidth));
        return (int) Math.ceil(capped / p);
    }

    /** First mounted slot for a clip whose local left edge is {@code clipLeft}. */
    int firstCandidate(float clipLeft) {
        int edge = Math.max(1, edgeSlots());
        return Math.max(0, (int) Math.floor(focus()) - edge - 1 - overhangSlots(-clipLeft));
    }

    /** Last mounted slot for a clip whose local right edge is {@code clipRight}. */
    int lastCandidate(float clipRight) {
        int edge = Math.max(1, edgeSlots());
        return Math.min(Math.max(0, count) - 1,
                (int) Math.ceil(focus()) + edge + 1 + overhangSlots(clipRight - viewportWidth));
    }

    /**
     * ref: archive_shelf_geometry.dart:24-31  origin(): the book's pull pose relative to its base
     * point. out[0] = dx, out[1] = dy, both px.
     */
    void origin(int index, float[] out) {
        if (out == null || out.length < 2) throw new IllegalArgumentException("out needs dx,dy");
        float weight = weight(index);
        float pull = pullDistance() * weight * (1.24f - .24f * weight);
        float lift = weight * weight * (3f - 2f * weight);
        out[0] = -pull * DEPTH_X;
        out[1] = baseY() - pull * DEPTH_Y - bodyHeight() * BASE_HEIGHT_FRACTION * lift;
    }

    /** ref: archive_wave.dart:1249-1250  count<2 collapses to 0, otherwise clamp to the catalogue. */
    private float clampFocus(float value) {
        if (count < 2) return 0f;
        return Math.max(0f, Math.min(count - 1, value));
    }
}
