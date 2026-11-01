package com.quietreader.app;

public final class ShelfCoreTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void near(float actual, float expected, float tolerance, String message) {
        check(Math.abs(actual - expected) <= tolerance,
                message + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) {
        thicknessCurve();
        variableWidthGeometry();
        directionLock();
        tapPolicy();
        System.out.println("PASS: " + checks + " shelf core checks");
    }

    private static void thicknessCurve() {
        near(SpineMetrics.normalized(-1), 0, 0, "negative characters clamp to zero");
        near(SpineMetrics.normalized(0), 0, 0, "empty book uses minimum spine");
        near(SpineMetrics.normalized(1_500_000), 1, .0001f, "ceiling reaches full thickness");
        near(SpineMetrics.normalized(Long.MAX_VALUE), 1, .0001f, "huge books stay clamped");
        float shortBook = SpineMetrics.normalized(10_000);
        float novel = SpineMetrics.normalized(165_449);
        check(shortBook > 0 && novel > shortBook && novel < 1, "curve is monotonic and saturating");
        near(SpineMetrics.homeDepthDp(0), 9, 0, "home minimum is 9dp");
        near(SpineMetrics.homeDepthDp(1), 27, 0, "home maximum is 27dp");
        near(SpineMetrics.shelfWidthDp(0), 28, 0, "shelf minimum is 28dp");
        near(SpineMetrics.shelfWidthDp(1), 52, 0, "shelf maximum is 52dp");
        check(SpineMetrics.homeDepthDp(novel) > SpineMetrics.homeDepthDp(shortBook),
                "longer text produces a deeper home spine");
    }

    private static void variableWidthGeometry() {
        ShelfGeometry geometry = new ShelfGeometry();
        geometry.set(new float[]{28, 52, 40}, 3, 16, 14);
        near(geometry.stop(0), 0, 0, "first centre stop");
        near(geometry.stop(1), 56, 0, "first variable-width pitch");
        near(geometry.stop(2), 118, 0, "second variable-width pitch");
        check(geometry.nearest(28) == 0, "halfway tie is deterministic");
        check(geometry.nearest(29) == 1, "past halfway selects next book");
        near(geometry.weight(0, 0), 1, 0, "settled book remains fully raised");
        near(geometry.weight(1, 56), 1, 0, "next settled book remains raised");
        near(geometry.weight(0, 28), .5f, .0001f, "first book lifts continuously at midpoint");
        near(geometry.weight(1, 28), .5f, .0001f, "second book shares midpoint lift");
        near(geometry.rubber(-100, 36), -35, .0001f, "left overscroll is damped and capped");
        near(geometry.rubber(300, 36), 154, .0001f, "right overscroll is damped and capped");
        check(geometry.flingTarget(0, -450, 3500, .12f) == 1,
                "leftward finger fling advances to the next book");
        check(geometry.flingTarget(118, -8000, 3500, .12f) == 2,
                "outward fling clamps at the final book");

        float[] polygon = new float[12], bounds = new float[4];
        geometry.silhouette(0, 0, 100, 20, 220, 18, polygon);
        geometry.bounds(polygon, bounds);
        near(bounds[0], 86, .001f, "front left is centred from real width");
        near(bounds[2], 123.24f, .01f, "projected right edge uses shared depth vector");
        near(bounds[1], -2.2f, .01f, "top face recedes upward");
        check(ShelfGeometry.contains(polygon, 100, 100), "front-face point hits silhouette");
        check(ShelfGeometry.contains(polygon, 118, 5), "top/side projected point hits silhouette");
        check(!ShelfGeometry.contains(polygon, 40, 100), "outside point misses silhouette");
    }

    private static void directionLock() {
        ShelfGesture gesture = new ShelfGesture(8, 1);
        gesture.begin(0, 0);
        check(gesture.move(90, 60) == ShelfGesture.State.HORIZONTAL,
                "slightly diagonal selection locks horizontal");
        check(!gesture.shouldClose(), "horizontal drag cannot close shelf");
        check(gesture.move(90, 120) == ShelfGesture.State.HORIZONTAL,
                "horizontal lock never flips to vertical");

        gesture.begin(0, 0);
        check(gesture.move(8, 8) == ShelfGesture.State.UNDECIDED,
                "ambiguous diagonal waits for intent");
        check(gesture.move(30, 10) == ShelfGesture.State.HORIZONTAL,
                "later horizontal dominance locks selection");
        near(gesture.horizontalTravel(40), 10, 0, "drag starts at lock point without a jump");

        gesture.begin(0, 0);
        check(gesture.move(4, 10) == ShelfGesture.State.VERTICAL_CLOSE,
                "clear downward intent locks close gesture");
        check(!gesture.shouldClose(), "short downward move does not close");
        gesture.move(4, 59.9f);
        check(!gesture.shouldClose(), "close threshold is not rounded down");
        gesture.move(4, 60.1f);
        check(gesture.shouldClose(), "deliberate 60dp pull closes shelf");
        check(gesture.move(200, 70) == ShelfGesture.State.VERTICAL_CLOSE,
                "vertical lock never flips to horizontal");

        gesture.begin(0, 0);
        gesture.move(2, -80);
        check(gesture.state() == ShelfGesture.State.UNDECIDED,
                "upward motion never enters vertical-close state");
        check(!gesture.shouldClose(), "upward motion cannot close shelf");

        gesture.begin(0, 0);
        gesture.move(3, 3);
        check(gesture.isTap(), "movement within slop remains a tap");
        gesture.move(20, 20);
        check(!gesture.isTap(), "large ambiguous movement is not a tap");
        gesture.cancel();
        check(!gesture.isActive() && !gesture.shouldClose(), "cancel consumes the gesture");
    }

    private static void tapPolicy() {
        check(!ShelfTapPolicy.shouldOpen(2, 1, true),
                "non-centred book first tap only selects");
        check(!ShelfTapPolicy.shouldOpen(1, 1, false),
                "tap during settling never opens");
        check(!ShelfTapPolicy.shouldOpen(-1, 1, true),
                "backdrop tap never opens");
        check(ShelfTapPolicy.shouldOpen(1, 1, true),
                "already-centred settled book opens on the next tap");
    }
}
