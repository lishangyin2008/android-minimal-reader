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
            for (float relative = -3f; relative <= 3f; relative += 0.75f) {
                double x = refX + ShelfOrbit.offsetX(relative, spread, W, H);
                double y = refY + ShelfOrbit.offsetY(relative, spread, W, H);
                check(Math.abs(Math.hypot(x, y) - radius) < 0.05, "radius at " + relative);
            }
        }
    }

    private static void spreadGroups() {
        // Spread 0 = gathered (0.34 rad), 1 = dispersed (1.48 rad), out-of-range clamps.
        near(ShelfOrbit.offsetX(1f, -4f, W, H), ShelfOrbit.offsetX(1f, 0f, W, H));
        near(ShelfOrbit.offsetY(1f, 9f, W, H), ShelfOrbit.offsetY(1f, 1f, W, H));
        double dx = -0.54 * W;
        double dy = -0.54 * H;
        double r = Math.hypot(dx, dy);
        double base = Math.atan2(dy, dx);
        near(ShelfOrbit.offsetX(1f, 0f, W, H), (float) (r * Math.cos(base + 0.34) - dx));
        near(ShelfOrbit.offsetY(1f, 1f, W, H), (float) (r * Math.sin(base + 1.48) - dy));
        double mid = 0.34 + (1.48 - 0.34) * 0.5;
        near(ShelfOrbit.offsetX(1f, 0.5f, W, H), (float) (r * Math.cos(base + mid) - dx));
    }

    private static void nonFiniteInputsAreSafe() {
        near(ShelfOrbit.offsetX(Float.NaN, 0f, W, H), 0f);
        near(ShelfOrbit.offsetY(1f, Float.POSITIVE_INFINITY, W, H), 0f);
        near(ShelfOrbit.offsetX(1f, 0f, 0f, H), 0f);
        near(ShelfOrbit.nearest(Float.NaN, 2, 5), 2f);
        eq(ShelfOrbit.snap(Float.NaN, Float.NaN, 5), 0);
        eq(ShelfOrbit.snap(1f, Float.POSITIVE_INFINITY, 5), 1);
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
