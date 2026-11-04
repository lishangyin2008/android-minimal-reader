import com.quietreader.app.ShelfOrbit;

/** Dependency-free checks; run with `java ShelfOrbitTest` (assertions are explicit). */
public final class ShelfOrbitTest {
    private static final float W = 1080f;
    private static final float H = 1920f;
    private static int checks;

    public static void main(String[] args) {
        wrapHandlesNegativesAndEmpty();
        nearestPicksClosestCyclicLane();
        snapProjectsVelocity();
        referenceIsOrigin();
        directionsMatchSign();
        pointsStayOnCircle();
        spreadGroups();
        nonFiniteInputsAreSafe();
        settledOffsetIsExactZero();
        departingCabinsClearViewport();
        displacedCabinKeepsScreenSizedClip();
        gridClipStaysOnScreenBand();
        sceneCullCoversDeparture();
        System.out.println("ShelfOrbitTest: " + checks + " checks passed");
    }

    private static void wrapHandlesNegativesAndEmpty() {
        eq(ShelfOrbit.wrap(-1, 5), 4);
        eq(ShelfOrbit.wrap(-11, 5), 4);
        eq(ShelfOrbit.wrap(7, 5), 2);
        eq(ShelfOrbit.wrap(3, 0), 0);
        eq(ShelfOrbit.wrap(3, -2), 0);
    }

    private static void nearestPicksClosestCyclicLane() {
        near(ShelfOrbit.nearest(4.2f, 0, 5), 5f);
        near(ShelfOrbit.nearest(0.2f, 4, 5), -1f);
        near(ShelfOrbit.nearest(-7.9f, 2, 5), -8f);
        near(ShelfOrbit.nearest(12.1f, -1, 5), 14f);
        near(ShelfOrbit.nearest(3f, 1, 0), 0f);
    }

    private static void snapProjectsVelocity() {
        eq(ShelfOrbit.snap(1.4f, 0f, 5), 1);
        eq(ShelfOrbit.snap(1.4f, 10f, 5), 3);      // 1.4 + 1.4 = 2.8 -> 3
        eq(ShelfOrbit.snap(1.4f, 1000f, 5), 4);    // clamped to +3 -> 4.4 -> 4
        eq(ShelfOrbit.snap(0.2f, -1000f, 5), -3);  // logical lane stays negative at the loop boundary
        eq(ShelfOrbit.snap(4.8f, 4f, 5), 5);
        eq(ShelfOrbit.snap(-.8f, -4f, 5), -1);
        eq(ShelfOrbit.snap(5.2f, 0f, 2), 5);
        eq(ShelfOrbit.snap(5f, 1000f, 1), 0);
        eq(ShelfOrbit.snap(2f, 5f, 0), 0);
    }

    private static void referenceIsOrigin() {
        for (float spread : new float[] {0f, 0.5f, 1f}) {
            near(ShelfOrbit.offsetX(0f, spread, W, H), 0f);
            near(ShelfOrbit.offsetY(0f, spread, W, H), 0f);
        }
    }

    private static void directionsMatchSign() {
        check(ShelfOrbit.offsetX(1f, 0f, W, H) > 0f, "positive x");
        check(ShelfOrbit.offsetY(1f, 0f, W, H) < 0f, "positive y is up");
        check(ShelfOrbit.offsetX(-1f, 0f, W, H) < 0f, "negative x");
        check(ShelfOrbit.offsetY(-1f, 0f, W, H) > 0f, "negative y is down");
        check(ShelfOrbit.offsetX(1f, 1f, W, H) > ShelfOrbit.offsetX(1f, 0f, W, H), "dispersal widens");
    }

    private static void pointsStayOnCircle() {
        double refX = 0.46 * W - W;
        double refY = 0.46 * H - H;
        double radius = Math.hypot(refX, refY);
        for (float spread : new float[] {0f, 0.3f, 1f}) {
            for (float relative = -0.75f; relative <= 0.75f; relative += 0.25f) {
                double x = refX + ShelfOrbit.offsetX(relative, spread, W, H);
                double y = refY + ShelfOrbit.offsetY(relative, spread, W, H);
                check(Math.abs(Math.hypot(x, y) - radius) < 0.05, "radius at " + relative);
            }
        }
    }

    private static void spreadGroups() {
        // Spread 0 = gathered (0.78 rad), 1 = dispersed (1.95 rad), out-of-range clamps.
        near(ShelfOrbit.offsetX(1f, -4f, W, H), ShelfOrbit.offsetX(1f, 0f, W, H));
        near(ShelfOrbit.offsetY(1f, 9f, W, H), ShelfOrbit.offsetY(1f, 1f, W, H));
        double dx = -0.54 * W;
        double dy = -0.54 * H;
        double r = Math.hypot(dx, dy);
        double base = Math.atan2(dy, dx);
        near(ShelfOrbit.offsetX(1f, 0f, W, H), (float) (r * Math.cos(base + 0.78) - dx));
        check(ShelfOrbit.offsetY(-1f, 1f, W, H) > H, "departed lower cabin clears entire viewport");
        float previous = ShelfOrbit.offsetX(1f, 1f, W, H);
        for (int i = 2; i <= 20; i++) {
            float next = ShelfOrbit.offsetX(i, 1f, W, H);
            check(next > previous, "outgoing cabins never loop back into screen");
            previous = next;
        }
        double mid = 0.78 + (1.95 - 0.78) * 0.5;
        near(ShelfOrbit.offsetX(1f, 0.5f, W, H), (float) (r * Math.cos(base + mid) - dx));
    }

    private static void gridClipStaysOnScreenBand() {
        float header = 160f, footer = 1800f;
        float[] band = new float[4];
        float tx = ShelfOrbit.offsetX(1f, 0f, W, H), ty = ShelfOrbit.offsetY(1f, 0f, W, H);
        ShelfOrbit.gridClip(tx, ty, W, header, footer, band);
        // Local band + cabin offset lands exactly on the fixed screen band.
        near(band[0] + tx, 0f); near(band[2] + tx, W);
        near(band[1] + ty, header); near(band[3] + ty, footer);
        // Cabin moved up (ty < 0): rows below the old local footer are now on screen and enumerated.
        check(ty < 0f && band[3] > footer, "displaced grid exposes rows below the local footer");
        check(ShelfOrbit.rowVisible(footer + 10f, 100f, band[1], band[3]), "exposed row is enumerated");
        check(!ShelfOrbit.rowVisible(band[3] + 1f, 100f, band[1], band[3]), "row below the band is skipped");
        check(!ShelfOrbit.rowVisible(band[1] - 101f, 100f, band[1], band[3]), "row above the band is skipped");
        ShelfOrbit.gridClip(0f, 0f, W, header, footer, band);
        near(band[0], 0f); near(band[1], header); near(band[2], W); near(band[3], footer);
    }

    private static void sceneCullCoversDeparture() {
        float spread = 0f;
        // Settled cabin and the cabin entering/leaving by one lane are all mounted while shown.
        for (float relative : new float[] {0f, .5f, 1f, -.5f, -1f}) {
            float x = ShelfOrbit.offsetX(relative, spread, W, H), y = ShelfOrbit.offsetY(relative, spread, W, H);
            check(ShelfOrbit.sceneMayShow(x, y, W, H, 0f), "cabin at " + relative + " stays mounted");
        }
        // Source rectangle just left the screen but the capped overhang can still be on screen.
        check(!(W + 1f < W) && ShelfOrbit.sceneMayShow(W + 1f, 0f, W, H, 0f), "departure keeps overhang mounted");
        check(ShelfOrbit.sceneMayShow(-W - 1f, 0f, W, H, 0f), "departure to the left keeps overhang");
        check(ShelfOrbit.sceneMayShow(0f, -H - 1f, W, H, 0f), "departure upward keeps overhang");
        // Fully gone (past the bounded margin) is culled, so the scene stays finite.
        check(!ShelfOrbit.sceneMayShow(2f * W, 0f, W, H, 0f), "far cabin culled right");
        check(!ShelfOrbit.sceneMayShow(-2f * W, 0f, W, H, 0f), "far cabin culled left");
        check(!ShelfOrbit.sceneMayShow(0f, 2f * H, W, H, 0f), "far cabin culled down");
        check(!ShelfOrbit.sceneMayShow(Float.NaN, 0f, W, H, 0f), "non-finite culled");
        // The overhang cap never exceeds the culling margin.
        check(ShelfOrbit.candidateOverhang(W) <= W, "overhang cap within cull margin");
    }

    private static void nonFiniteInputsAreSafe() {
        near(ShelfOrbit.offsetX(Float.NaN, 0f, W, H), 0f);
        near(ShelfOrbit.offsetY(1f, Float.POSITIVE_INFINITY, W, H), 0f);
        near(ShelfOrbit.offsetX(1f, 0f, 0f, H), 0f);
        near(ShelfOrbit.nearest(Float.NaN, 2, 5), 2f);
        eq(ShelfOrbit.snap(Float.NaN, Float.NaN, 5), 0);
        eq(ShelfOrbit.snap(1f, Float.POSITIVE_INFINITY, 5), 1);
    }

    /** The touch gate in ShelfView requires exact 0f, so settled cabins must not carry float residue. */
    private static void settledOffsetIsExactZero() {
        float[][] sizes = {
            {1440f, 3200f}, {1080f, 1920f}, {800f, 1280f}, {1200f, 800f}, {720f, 1280f},
            {1080f, 2400f}, {1440f, 2560f}, {411f, 891f}, {360f, 740f}, {2560f, 1600f}
        };
        for (float[] size : sizes) {
            for (float spread = 0f; spread <= 1.0001f; spread += .25f) {
                check(ShelfOrbit.offsetX(0f, spread, size[0], size[1]) == 0f, "exact zero x at " + size[0] + "x" + size[1]);
                check(ShelfOrbit.offsetY(0f, spread, size[0], size[1]) == 0f, "exact zero y at " + size[0] + "x" + size[1]);
                check(ShelfOrbit.offsetX(-0f, spread, size[0], size[1]) == 0f, "exact zero for negative zero x");
                check(ShelfOrbit.offsetY(-0f, spread, size[0], size[1]) == 0f, "exact zero for negative zero y");
                // A small nonzero relative must still move the cabin.
                check(ShelfOrbit.offsetX(1e-4f, spread, size[0], size[1]) != 0f, "small motion x at " + size[0] + "x" + size[1]);
                check(ShelfOrbit.offsetY(1e-4f, spread, size[0], size[1]) != 0f, "small motion y at " + size[0] + "x" + size[1]);
            }
        }
    }

    private static void departingCabinsClearViewport() {
        for (float width : new float[] {320f, 393f, 851f}) {
            for (float height : new float[] {393f, 851f, 1200f}) {
                check(ShelfOrbit.offsetX(4f, 0f, width, height) > width,
                    "positive lane limit is beyond the whole viewport");
                check(ShelfOrbit.offsetY(-4f, 0f, width, height) > height,
                    "negative lane limit is beyond the whole viewport");
                float previousX = ShelfOrbit.offsetX(2f, 0f, width, height);
                for (float lane = 2.1f; lane <= 4f; lane += .1f) {
                    float x = ShelfOrbit.offsetX(lane, 0f, width, height);
                    check(x > previousX, "outgoing logical cabin never reverses");
                    previousX = x;
                }
            }
        }
    }

    /**
     * The cabin view is fixed and screen-sized; its content moves by the orbit offset. Whatever is
     * on screen must stay inside the clip, including covers whose own x/y is outside [0,W]x[0,H].
     */
    private static void displacedCabinKeepsScreenSizedClip() {
        final float top = 120f;
        float[] rect = new float[4];
        for (float relative : new float[] {-1.5f, -1f, -.4f, 0f, .4f, 1f, 1.5f}) {
            for (float spread : new float[] {0f, .5f, 1f}) {
                float tx = ShelfOrbit.offsetX(relative, spread, W, H);
                float ty = ShelfOrbit.offsetY(relative, spread, W, H);
                boolean any = ShelfOrbit.visibleLocalRect(tx, ty, W, H, top, rect);
                // Shifting the local clip by the offset must give back the fixed screen clip.
                check(any, "a screen taller than the header always has a clip");
                near(rect[0] + tx, 0f);
                near(rect[2] + tx, W);
                near(rect[1] + ty, top);
                near(rect[3] + ty, H);
            }
        }
        // A cover straddling the cabin's old left edge (local x = -60..40) of a cabin pushed right
        // by 200px is on screen at 140..240. The clip must contain it; the old [0,W] bound did not.
        check(ShelfOrbit.visibleLocalRect(200f, 0f, W, H, top, rect), "pushed cabin is visible");
        check(rect[0] <= -60f && rect[2] >= 40f, "cover across local x = 0 stays inside the clip");
        // Same for the bottom edge of a cabin lifted by 300px: a cover at local y = H-40..H+60.
        check(ShelfOrbit.visibleLocalRect(0f, -300f, W, H, top, rect), "lifted cabin is visible");
        check(rect[3] >= H - 40f + 100f, "cover across local y = H stays inside the clip");
        // A cabin pushed down past the header: only rows below the header remain, in local terms.
        check(ShelfOrbit.visibleLocalRect(0f, 80f, W, H, top, rect), "lowered cabin is visible");
        near(rect[1], top - 80f);
        // A settled cabin reproduces the plain header-clipped screen.
        check(ShelfOrbit.visibleLocalRect(0f, 0f, W, H, top, rect), "settled cabin is visible");
        near(rect[0], 0f); near(rect[1], top); near(rect[2], W); near(rect[3], H);
        // A viewport no taller than the header, and bad input, report nothing.
        check(!ShelfOrbit.visibleLocalRect(0f, 0f, W, top, top, rect), "header-only screen is empty");
        check(!ShelfOrbit.visibleLocalRect(Float.NaN, 0f, W, H, top, rect), "NaN offset is empty");
        check(!ShelfOrbit.visibleLocalRect(0f, 0f, 0f, H, top, rect), "zero width is empty");
        check(!ShelfOrbit.visibleLocalRect(0f, 0f, W, H, top, new float[2]), "short output is rejected");
    }

    private static void eq(int actual, int expected) {
        check(actual == expected, "expected " + expected + " but was " + actual);
    }

    private static void near(float actual, float expected) {
        check(Math.abs(actual - expected) < 0.01f, "expected " + expected + " but was " + actual);
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
