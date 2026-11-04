import com.quietreader.app.ShelfOrbit;

/**
 * Dependency-free checks for the beta05 group-tab navigation maths; run with `java ShelfGroupTabsTest`.
 * The Compose code itself (ShelfPager.kt / ShelfChrome.kt) is not exercised here.
 */
public final class ShelfGroupTabsTest {
    private static final String PAGER = "app/src/main/kotlin/com/quietreader/app/ShelfPager.kt";
    private static final String CHROME = "app/src/main/kotlin/com/quietreader/app/ShelfChrome.kt";
    /** Lanes a gathered cabin is moved away before re-entering a far target; read from ShelfPager.kt. */
    private static float JUMP_MARGIN;
    private static final float[][] SCREENS = {
        {360f, 640f}, {720f, 1280f}, {1080f, 1920f}, {1920f, 1080f}, {2400f, 1080f}, {640f, 360f}};
    private static int checks;

    public static void main(String[] args) throws Exception {
        String pager = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(PAGER)), "UTF-8");
        String chrome = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(CHROME)), "UTF-8");
        sourceContract(pager, chrome);
        tabTargetTakesShortestWay();
        tabTargetKeepsGroupIdentity();
        degenerateGroupCounts();
        farJumpEntryIsOffscreen();
        farJumpExitIsOffscreen();
        System.out.println("ShelfGroupTabsTest: " + checks + " checks passed");
    }

    /** The slider is gone, tabs route through the pager, and the far-jump constant is the one tested below. */
    private static void sourceContract(String pager, String chrome) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("const val JumpMargin = ([0-9.]+)f").matcher(pager);
        ok(m.find(), "JumpMargin constant present in ShelfPager.kt");
        JUMP_MARGIN = Float.parseFloat(m.group(1));
        ok(!pager.contains("GroupRail"), "slider composable removed");
        ok(!pager.contains("分组滑条"), "slider semantics removed");
        ok(pager.contains("requestGroup"), "pager registers the tab hook");
        ok(chrome.contains("requestGroup"), "tabs call the pager hook");
        ok(chrome.contains("horizontalScroll"), "tab row scrolls horizontally");
        ok(pager.contains("lowerBook()") && pager.indexOf("lowerBook()") < pager.indexOf("gatherCabins(160)"),
                "settle lowers the book before gathering");
        ok(pager.contains("awaitVerticalTouchSlopOrCancellation") && !pager.contains("detectDragGestures"),
                "header drag claims vertical movement only");
    }

    /** settle() is called with nearest(position, tabIndex, count): never more than half the ring away. */
    private static void tabTargetTakesShortestWay() {
        for (int count = 2; count <= 12; count++) {
            for (int target = 0; target < count; target++) {
                for (float position = -30.4f; position <= 30.4f; position += 0.37f) {
                    float lane = ShelfOrbit.nearest(position, target, count);
                    ok(Math.abs(lane - position) <= count / 2f + 1e-3f,
                            "nearest lane within half a ring: count=" + count + " pos=" + position);
                }
            }
        }
    }

    /** The landed group (wrap of the lane) is the tapped tab, including after many revolutions. */
    private static void tabTargetKeepsGroupIdentity() {
        for (int count = 1; count <= 9; count++) {
            for (int target = 0; target < count; target++) {
                for (float position : new float[] {-1234.6f, -7f, 0f, 0.5f, 3.49f, 9999.2f}) {
                    int lane = Math.round(ShelfOrbit.nearest(position, target, count));
                    eq(ShelfOrbit.wrap(lane, count), target);
                }
            }
        }
    }

    /** Empty and single-group lists never produce a non-zero lane or negative index. */
    private static void degenerateGroupCounts() {
        eq(ShelfOrbit.wrap(5, 0), 0);
        eq(ShelfOrbit.wrap(-5, 1), 0);
        eq(ShelfOrbit.snap(7.3f, 9f, 1), 0);
        eq(ShelfOrbit.snap(7.3f, 9f, 0), 0);
        ok(ShelfOrbit.nearest(Float.NaN, 0, 3) == 0f, "NaN position is safe");
        // Two groups: a tab is always at most one lane away, in either direction.
        for (float position = -4f; position <= 4f; position += 0.25f) {
            for (int target = 0; target < 2; target++) {
                ok(Math.abs(ShelfOrbit.nearest(position, target, 2) - position) <= 1f + 1e-3f,
                        "two groups: tab within one lane");
            }
        }
    }

    /** A gathered cabin JUMP_MARGIN lanes away (the re-entry start of a far jump) is fully off screen. */
    private static void farJumpEntryIsOffscreen() {
        for (float[] s : SCREENS) {
            for (int sign = -1; sign <= 1; sign += 2) {
                ok(offscreen(sign * JUMP_MARGIN, s[0], s[1]), "entry offscreen " + s[0] + "x" + s[1] + " sign " + sign);
                // Anything farther stays off screen too (no re-entry from a wrapped-around position).
                for (float more = 0f; more <= 2f; more += 0.25f) {
                    ok(offscreen(sign * (JUMP_MARGIN + more), s[0], s[1]), "farther stays offscreen");
                }
            }
        }
    }

    /** The exit leg ends at JUMP_MARGIN lanes from the starting lane, so the old group leaves visibly. */
    private static void farJumpExitIsOffscreen() {
        for (float[] s : SCREENS) {
            ok(offscreen(JUMP_MARGIN, s[0], s[1]) && offscreen(-JUMP_MARGIN, s[0], s[1]), "exit offscreen");
        }
    }

    private static boolean offscreen(float relative, float w, float h) {
        float tx = ShelfOrbit.offsetX(relative, 0f, w, h);
        float ty = ShelfOrbit.offsetY(relative, 0f, w, h);
        return tx <= -w || tx >= w || ty <= -h || ty >= h;
    }

    private static void eq(int actual, int expected) {
        checks++;
        if (actual != expected) throw new AssertionError("expected " + expected + " but was " + actual);
    }

    private static void ok(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
}
