package com.quietreader.app;

/**
 * Plain-Java checks for {@link ShelfWaveModel}. Run from the project root:
 * {@code javac ... ShelfWaveModel.java tests/ShelfWaveModelTest.java} then
 * {@code java com.quietreader.app.ShelfWaveModelTest}.
 * Expected numbers are the reference formulas evaluated at density 1 (so they read as dp).
 */
public final class ShelfWaveModelTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void near(float actual, float expected, float tolerance, String message) {
        check(Math.abs(actual - expected) <= tolerance,
                message + " (expected " + expected + ", got " + actual + ")");
    }

    private static ShelfWaveModel model(int count, float widthDp, float heightDp, float density) {
        ShelfWaveModel model = new ShelfWaveModel();
        model.configure(count, widthDp * density, heightDp * density, density);
        return model;
    }

    public static void main(String[] args) {
        constants();
        densityScaling();
        focusClamp();
        weightFalloff();
        railMonotonic();
        originPull();
        edgeSlots();
        selectionSuppression();
        displacedClipRange();
        System.out.println("PASS: " + checks + " shelf wave checks");
    }

    private static void constants() {
        ShelfWaveModel small = model(6, 320, 568, 1f);
        check(small.count() == 6, "count is stored");
        near(small.viewportWidth(), 320f, 0f, "viewport width is recorded in px");
        near(small.viewportHeight(), 568f, 0f, "viewport height is recorded in px");
        near(small.spine(), 14f, 0f, "320dp spine saturates at the 14dp floor");
        near(small.pitch(), 25f, 0f, "pitch = spine + 11dp");
        near(small.cover(), 102.4f, .0001f, "cover = width*.32");
        near(small.bodyHeight(), 169.91864f, .001f, "body height = (cover-20)*166/118+54");
        near(small.footprint(), 81.584f, .001f, "footprint = spine + cover*depthX");
        near(small.pullDistance(), 86.016f, .001f, "pull = cover*.84");
        near(small.baseY(), 144.67119f, .01f, "baseY = -cover*depthY + bodyHeight*.60 + 12");
        near(small.rowHeight(), 374.58982f, .01f, "rowHeight = baseY + bodyHeight + 60");
        near(small.depthX(), .66f, 0f, "depthX is the reference scalar");
        near(small.depthY(), -.30f, 0f, "depthY is the reference scalar");
        near(small.cover() * small.depthX(), small.footprint() - small.spine(), .001f,
                "the depth vector is cover*depthX, not a second constant");

        ShelfWaveModel mid = model(6, 393, 851, 1f);
        near(mid.spine(), 16.899f, .0001f, "393dp spine is the unclamped fraction");
        near(mid.pitch(), 27.899f, .0001f, "393dp pitch");
        near(mid.cover(), 125.76f, .0001f, "393dp cover");
        near(mid.bodyHeight(), 202.78102f, .001f, "393dp body height");
        near(mid.baseY(), 171.39661f, .01f, "393x851 baseY");
        near(mid.rowHeight(), 434.17763f, .01f, "393x851 rowHeight");

        ShelfWaveModel wide = model(10, 851, 393, 1f);
        near(wide.spine(), 18f, 0f, "851dp spine saturates at the 18dp cap");
        near(wide.pitch(), 29f, 0f, "851dp pitch");
        near(wide.cover(), 128f, 0f, "851dp cover saturates at 128dp");
        near(wide.bodyHeight(), 205.9322f, .001f, "851dp body height");
        near(wide.baseY(), 173.95932f, .01f, "851x393 baseY uses bodyHeight (no viewport dependence)");
        near(wide.rowHeight(), 439.89152f, .01f, "851x393 rowHeight");
    }

    private static void densityScaling() {
        ShelfWaveModel base = model(6, 393, 851, 1f);
        ShelfWaveModel dense = model(6, 393, 851, 2f);
        near(dense.viewportWidth(), 786f, 0f, "density 2 doubles the recorded px width");
        near(dense.spine(), base.spine() * 2f, .001f, "spine scales with density");
        near(dense.pitch(), base.pitch() * 2f, .001f, "pitch scales with density");
        near(dense.cover(), base.cover() * 2f, .001f, "cover scales with density");
        near(dense.bodyHeight(), base.bodyHeight() * 2f, .01f, "body height scales with density");
        near(dense.footprint(), base.footprint() * 2f, .001f, "footprint scales with density");
        near(dense.baseY(), base.baseY() * 2f, .01f, "baseY scales with density");
        near(dense.rowHeight(), base.rowHeight() * 2f, .01f, "rowHeight scales with density");
        near(dense.railY(1f), base.railY(1f) * 2f, .001f, "railY scales with density");
        check(dense.edgeSlots() == base.edgeSlots(), "edgeSlots is scale invariant");

        ShelfWaveModel fallback = new ShelfWaveModel();
        fallback.configure(3, 393, 851, 0f);
        near(fallback.spine(), 16.899f, .0001f, "non-positive density falls back to 1");
    }

    private static void focusClamp() {
        ShelfWaveModel model = model(10, 393, 851, 1f);
        near(model.focus(), 0f, 0f, "focus starts on the first lane");
        model.move(-3f);
        near(model.focus(), 0f, 0f, "focus clamps below the first book");
        model.move(99f);
        near(model.focus(), 9f, 0f, "focus clamps past the last book");
        model.move(4.5f);
        near(model.focus(), 4.5f, 0f, "focus stays continuous between lanes");
        model.move(3.999f);
        near(model.focus(), 3.999f, 0f, "fractional focus survives");
        model.move(9f);
        model.configure(5, 393, 851, 1f);
        near(model.focus(), 4f, 0f, "a smaller catalogue re-clamps focus");

        ShelfWaveModel single = model(1, 393, 851, 1f);
        single.move(7f);
        near(single.focus(), 0f, 0f, "one book keeps focus on lane zero");
        near(single.weight(0), 1f, 0f, "the single book stays fully raised");
        ShelfWaveModel empty = model(0, 393, 851, 1f);
        empty.move(3f);
        near(empty.focus(), 0f, 0f, "an empty shelf has no focus lane");
    }

    private static void weightFalloff() {
        ShelfWaveModel model = model(10, 393, 851, 1f);
        model.move(4f);
        near(model.weight(4), 1f, 0f, "settled book is fully raised");
        near(model.weight(3), .23784636f, .00005f, "one lane left matches the cosine square");
        near(model.weight(5), .23784636f, .00005f, "one lane right matches the cosine square");
        near(model.weight(6), 0f, 0f, "two lanes away is outside the radius");
        near(model.weight(2), 0f, 0f, "radius boundary is silent");
        model.move(4.5f);
        near(model.weight(4), .74384747f, .00005f, "half-lane shares the crest");
        near(model.weight(5), .74384747f, .00005f, "half-lane neighbour matches");

        ShelfWaveModel trace = model(5, 393, 851, 1f);
        trace.move(.53f);
        near(trace.weight(2), .00011264f, .000002f, "just inside the radius keeps a trace");
        near(trace.weight(3), 0f, 0f, "past the radius the weight is exactly zero");
        check(trace.weight(2) > 0f, "the trace is a real pull, not a clamp");
    }

    private static void railMonotonic() {
        ShelfWaveModel model = model(10, 393, 851, 1f);
        near(model.railY(0f), 0f, 0f, "rail origin is the focus lane");
        near(model.railY(1f), 2.95f, .0001f, "railY(1) = 2.5 + .45");
        near(model.railY(2f), 6.8f, .0001f, "railY(2) = 5 + 1.8");
        near(model.railY(4f), 17.2f, .0001f, "railY(4) = 10 + 7.2");
        near(model.railY(7f), 39.55f, .0001f, "railY(7) = 17.5 + 22.05");
        near(model.railY(-1f), -2.05f, .0001f, "railY(-1) is shallow and below the rail");
        near(model.railY(-7f), 4.55f, .0001f, "railY(-7) climbs back up: the formula is a parabola");
        near(model.railY(10f), 39.55f, .0001f, "railY clamps beyond +7");
        near(model.railY(-10f), 4.55f, .0001f, "railY clamps beyond -7");
        // ref: archive_shelf_geometry.dart:19-22 is d*2.5 + d*d*.45, so the left half dips before
        // rising again; only the right half is monotonic. The test pins that real shape.
        float previous = model.railY(0f);
        boolean increasing = true;
        for (int step = 1; step <= 28; step++) {
            float rail = model.railY(step * .25f);
            if (rail < previous - .0001f) increasing = false;
            previous = rail;
        }
        check(increasing, "railY increases monotonically on the rising (right) half");
        near(model.railY(-2.5f), -3.4375f, .0001f, "left half dips below the rail");
        near(model.railY(-7f) - model.railY(-2.5f), 7.9875f, .0001f,
                "left half climbs back before the +7 clamp");
    }

    private static void originPull() {
        ShelfWaveModel model = model(10, 393, 851, 1f);
        float[] out = new float[2];
        model.move(4f);
        model.origin(9, out);
        near(out[0], 0f, 0f, "an idle book has no horizontal pull");
        near(out[1], model.baseY(), .001f, "an idle book sits on the rail");
        model.origin(4, out);
        near(out[0], -model.pullDistance() * .66f, .001f,
                "the settled book pulls forward by pullDistance*depthX");
        near(out[1], 81.41952f, .001f, "the settled book lifts to the crest");
        check(out[1] < model.baseY(), "the crest is above the rail");

        model.move(4.5f);
        model.origin(4, out);
        near(out[0], -55.05035f, .001f, "mid-weight pull is partway out");
        near(out[1], 94.610596f, .001f, "mid-weight lift is partway up");
        check(out[1] < model.baseY() && out[1] > 81.41952f,
                "the mid pose lies strictly between the rail and the crest");

        boolean rejected;
        try {
            model.origin(0, new float[1]);
            rejected = false;
        } catch (IllegalArgumentException expected) {
            rejected = true;
        }
        check(rejected, "a buffer without dx,dy is rejected");
    }

    private static void edgeSlots() {
        check(model(6, 320, 568, 1f).edgeSlots() == 14, "320dp edge pool is 14 slots");
        check(model(6, 393, 851, 1f).edgeSlots() == 16, "393dp edge pool is 16 slots");
        check(model(10, 851, 393, 1f).edgeSlots() >= 21,
                "851dp edge pool reserves at least the reference reach (got "
                        + model(10, 851, 393, 1f).edgeSlots() + ")");
        check(model(6, 393, 851, 2f).edgeSlots() == 16, "edgeSlots does not depend on density");
        check(model(0, 393, 851, 1f).edgeSlots() == 16, "an empty shelf still reports its reach");
    }
    private static void displacedClipRange() {
        float w = 1080f, h = 1920f;
        ShelfWaveModel m = model(400, w, h, 1f);
        m.move(200f);
        float tx = ShelfOrbit.offsetX(1f, 0f, w, h);
        check(tx > 800f, "real orbit offset for one lane is " + tx);
        int edge = Math.max(1, m.edgeSlots());
        int settledFirst = m.firstCandidate(0f), settledLast = m.lastCandidate(w);
        check(settledFirst == 200 - edge - 1, "settled first is the base reach");
        check(settledLast == 200 + edge + 1, "settled last is the base reach");
        float pitch = m.pitch();
        // The slot just outside the old range sits at local x = w/2 - (200 - slot) * pitch.
        int outside = settledFirst - 1;
        float centreX = w * .5f - (200 - outside) * pitch;
        // ShelfView clips a displaced cabin to local x [-tx, w - tx]; that book is inside it.
        check(centreX >= -tx && centreX < 0f, "omitted book is in the exposed strip (x=" + centreX + ")");
        check(m.firstCandidate(-tx) <= outside, "corrected range includes the omitted book");
        int outsideRight = settledLast + 1;
        float rightX = w * .5f + (outsideRight - 200) * pitch;
        check(rightX > w && rightX <= w + tx, "right omitted book is in the exposed strip");
        check(m.lastCandidate(w + tx) >= outsideRight, "corrected range includes the right book");
        int cap = (int) Math.ceil(w * .5f / pitch);
        check(settledFirst - m.firstCandidate(-tx) <= cap, "left growth is bounded by the cap");
        check(m.lastCandidate(w + tx) - settledLast <= cap, "right growth is bounded by the cap");
        check(m.firstCandidate(-10f * w) == m.firstCandidate(-tx) || m.firstCandidate(-10f * w) >= settledFirst - cap,
                "unbounded clips stay capped");
        check(m.firstCandidate(10f) == settledFirst && m.lastCandidate(w - 10f) == settledLast,
                "an inset clip never shrinks below the base reach");
        check(m.firstCandidate(Float.NaN) == settledFirst, "NaN clip falls back to the base reach");
    }

    private static void selectionSuppression() {
        ShelfWaveModel model = model(12, 393, 851, 1f);
        float[] out = new float[2];
        for (int focus = 0; focus < 12; focus++) {
            model.move(focus);
            model.setSelectionLift(0f);
            for (int book = 0; book < 12; book++) {
                model.origin(book, out);
                near(out[0], 0f, .001f, "moving group never pulls any book forward");
                near(out[1], model.baseY(), .001f, "moving group leaves every book on its rail");
            }
            model.setSelectionLift(1f);
            model.origin(focus, out);
            check(out[1] < model.baseY(), "remembered book rises after group settles");
        }
    }

}
