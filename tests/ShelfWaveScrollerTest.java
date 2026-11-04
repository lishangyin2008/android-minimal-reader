package com.quietreader.app;

/**
 * ShelfWaveScroller 的纯 Java 单元测试：状态、跟手拖动、松手投影、单调收敛、边界。
 *
 * <p>运行：{@code java -cp <out> com.quietreader.app.ShelfWaveScrollerTest}
 * 无第三方依赖；失败抛 AssertionError（退出码 1），全部通过打印
 * {@code PASS: N shelf scroller checks} 并退出码 0。
 */
public final class ShelfWaveScrollerTest {

    private static final float PITCH = 300f;      // 单本间距（物理 px）
    private static final float DENSITY = 2.5f;    // DisplayMetrics.density
    private static final float MIN_VEL_BOOKS = (float) (50.0 * DENSITY / PITCH); // = 0.41667 本/秒
    private static final long FRAME_MS = 16;
    /** beta04 reference friction / landing spring of the projection (independent of the class constants). */
    private static final double REF_DRAG_RATE = 4.8, REF_OMEGA = 13.0;

    private static int checks;

    public static void main(String[] args) {
        contents();
        dragFollowsFinger();
        releaseSmallSnapsNearest();
        releaseDirectionalProjection();
        runwayCorrection();
        modestInertiaAndMonotonicSnap();
        releaseClampedAtEnds();
        cancelDrag();
        degenerateCounts();
        robustness();
        System.out.println("PASS: " + checks + " shelf scroller checks");
    }

    // ------------------------------------------------------------------ checks helpers

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void near(float actual, float expected, float tolerance, String message) {
        check(Math.abs(actual - expected) <= tolerance,
                message + " (expected " + expected + ", got " + actual + ")");
    }

    private static ShelfWaveScroller shelf(int count, int focus) {
        ShelfWaveScroller scroller = new ShelfWaveScroller();
        scroller.setCount(count);
        scroller.setFocus(focus);
        return scroller;
    }

    /** 以 16ms 步长跑到静止；同时统计单调性与是否越过目标。 */
    private static int settle(ShelfWaveScroller scroller, float target, boolean increasing,
                              int maxFrames, String label) {
        float previous = scroller.position();
        int frames = 0;
        boolean monotonic = true, overshot = false, inBounds = true;
        while (scroller.isAnimating() && frames < maxFrames) {
            scroller.advance(FRAME_MS);
            frames++;
            float now = scroller.position();
            monotonic &= increasing ? now >= previous - 1e-5f : now <= previous + 1e-5f;
            overshot |= increasing ? now > target + 1e-4f : now < target - 1e-4f;
            inBounds &= now >= -1e-4f && now <= Math.max(0f, scroller.count() - 1) + 1e-4f;
            previous = now;
        }
        check(frames < maxFrames, label + " settles within " + maxFrames + " frames");
        check(frames > 1, label + " actually animates instead of jumping");
        check(!scroller.isAnimating(), label + " reports rest when done");
        check(monotonic, label + " approaches its target monotonically");
        check(!overshot, label + " never overshoots its target");
        check(inBounds, label + " never leaves [0,count-1]");
        near(scroller.position(), target, 1e-4f, label + " lands exactly on the lane");
        return frames;
    }

    /** 参考 archive_scroll_simulation.dart:18-28 的投影公式，独立复算（用于对拍）。 */
    private static int projectedLane(float position, float fingerVelocity, int count) {
        double scroll = -fingerVelocity / PITCH;              // px/s -> 本/秒
        double speed = Math.abs(scroll);
        double minimum = 50.0 * DENSITY / PITCH;
        double release = speed >= minimum && speed > 0 ? scroll : 0.0;
        double destination = Math.round(position + release / REF_DRAG_RATE);
        if (release != 0 && (destination - position) * Math.signum(release) < speed / REF_OMEGA) {
            double runway = position + release / REF_OMEGA;
            destination = release > 0 ? Math.ceil(runway) : Math.floor(runway);
        }
        int lane = (int) Math.round(destination);
        return Math.max(0, Math.min(count - 1, lane));
    }

    // ------------------------------------------------------------------ 状态与夹取

    private static void contents() {
        ShelfWaveScroller empty = new ShelfWaveScroller();
        check(!empty.isAnimating(), "fresh scroller is idle");
        near(empty.position(), 0, 0, "fresh scroller sits at 0");
        check(empty.focus() == 0, "fresh scroller focuses 0");

        empty.setCount(0);
        near(empty.position(), 0, 0, "empty shelf position clamps to 0");
        check(empty.focus() == 0, "empty shelf focus is 0");
        check(!empty.advance(FRAME_MS), "empty shelf advance reports rest");

        ShelfWaveScroller scroller = shelf(10, 5);
        check(scroller.count() == 10, "count is stored");
        check(scroller.focus() == 5, "setFocus lands on the requested book");
        near(scroller.position(), 5, 0, "setFocus is instant (no animation)");
        check(!scroller.isAnimating(), "setFocus is not animating");

        scroller.setFocus(-3);
        check(scroller.focus() == 0, "negative focus clamps to first book");
        scroller.setFocus(99);
        check(scroller.focus() == 9, "oversized focus clamps to last book");
        near(scroller.position(), 9, 0, "clamped focus position");

        scroller.setFocus(5);
        scroller.setCount(4);
        check(scroller.count() == 4, "shrink updates count");
        check(scroller.focus() == 3, "shrink clamps focus into range");
        near(scroller.position(), 3, 0, "shrink clamps position into range");

        scroller.setCount(0);
        check(scroller.focus() == 0 && scroller.position() == 0, "count 0 re-clamps to 0");
        scroller.setCount(1);
        check(scroller.focus() == 0, "single book focuses 0");
        scroller.setFocus(4);
        near(scroller.position(), 0, 0, "single book cannot scroll away");

        scroller.setCount(10);
        scroller.setFocus(2);
        scroller.endDrag(-3000, PITCH, DENSITY);
        scroller.advance(FRAME_MS);
        check(scroller.isAnimating(), "a real fling animates");
        scroller.setFocus(7);
        check(!scroller.isAnimating(), "setFocus cancels a running animation");
        near(scroller.position(), 7, 0, "setFocus wins over the in-flight animation");
        check(!scroller.advance(FRAME_MS), "no animation remains after setFocus");
    }

    // ------------------------------------------------------------------ 跟手拖动

    private static void dragFollowsFinger() {
        ShelfWaveScroller scroller = shelf(10, 3);
        scroller.beginDrag(1000);
        scroller.drag(850, PITCH, DENSITY);
        near(scroller.position(), 3.5f, 1e-4f, "finger left by half pitch advances half a book");
        scroller.drag(700, PITCH, DENSITY);
        near(scroller.position(), 4.0f, 1e-4f, "dragging keeps following the finger");
        scroller.drag(1000, PITCH, DENSITY);
        near(scroller.position(), 3.0f, 1e-4f, "dragging back is symmetric");
        check(!scroller.isAnimating(), "dragging never animates");

        scroller.setFocus(0);
        scroller.beginDrag(1000);
        scroller.drag(2000, PITCH, DENSITY);
        near(scroller.position(), 0f, 0f, "dragging past the first book clamps (reference clamps non-repeat mode)");

        scroller.setFocus(9);
        scroller.beginDrag(0);
        scroller.drag(-2000, PITCH, DENSITY);
        near(scroller.position(), 9f, 0f, "dragging past the last book clamps");

        scroller.setFocus(2);
        scroller.beginDrag(0);
        scroller.drag(300, 0, 0);
        near(scroller.position(), 1f, 0f, "invalid pitch/density fall back instead of dividing by zero");
    }

    // ------------------------------------------------------------------ 轻甩吸附最近

    private static void releaseSmallSnapsNearest() {
        // 位置 3.4，松手速度 40px/s：|0.133| 本/秒 < 最小甩动速度 0.4167 本/秒 -> 弹簧吸附最近本 3
        ShelfWaveScroller up = shelf(10, 3);
        up.beginDrag(1000);
        up.drag(880, PITCH, DENSITY);
        near(up.position(), 3.4f, 1e-4f, "setup drag reaches 3.4");
        up.endDrag(-40, PITCH, DENSITY);
        check(up.isAnimating(), "small release starts the snap animation");
        int frames = settle(up, 3f, false, 400, "small release above 3.0");
        check(frames > 10, "snap is an animation, not a jump");
        check(up.focus() == 3, "small release snaps to the nearest book");

        // 位置 2.6，松手速度 30px/s：吸附到 3
        ShelfWaveScroller down = shelf(10, 2);
        down.beginDrag(1000);
        down.drag(820, PITCH, DENSITY);
        near(down.position(), 2.6f, 1e-4f, "setup drag reaches 2.6");
        down.endDrag(30, PITCH, DENSITY);
        settle(down, 3f, true, 400, "small release below 3.0");
        check(down.focus() == 3, "small release below a lane snaps forward to it");

        // 速度正好为 0 的松手：吸附到最近整本
        ShelfWaveScroller zero = shelf(10, 3);
        zero.beginDrag(1000);
        zero.drag(820, PITCH, DENSITY);
        near(zero.position(), 3.6f, 1e-4f, "setup drag reaches 3.6");
        zero.endDrag(0, PITCH, DENSITY);
        near(zero.position(), 3.6f, 1e-4f, "release does not teleport before advancing");
        settle(zero, 4f, true, 400, "zero velocity release");
        check(zero.focus() == 4, "zero velocity snaps to the nearest lane");

        // 恰好落在整本上时轻甩不启动动画
        ShelfWaveScroller aligned = shelf(10, 4);
        aligned.endDrag(-40, PITCH, DENSITY);
        check(!aligned.isAnimating(), "slow release already on a lane stays put");
        near(aligned.position(), 4, 0, "aligned slow release keeps its lane");
    }

    // ------------------------------------------------------------------ 方向性投影

    private static void releaseDirectionalProjection() {
        // 800px/s 左甩 = 2.667 本/秒；投影 800/300/4.8 = 0.556 本 -> 3.606 取整到 4
        ShelfWaveScroller one = shelf(10, 3);
        int expected = projectedLane(3, -800, 10);
        check(expected == 4, "independent reference formula projects 3 -> 4");
        one.endDrag(-800, PITCH, DENSITY);
        settle(one, 4f, true, 200, "medium fling advances one book");
        check(one.focus() == expected, "medium fling matches the reference projection");

        // 2500px/s 左甩 = 8.333 本/秒：先摩擦滑行再三分式落地，跨 2 本到 4
        ShelfWaveScroller two = shelf(10, 2);
        int expectedTwo = projectedLane(2, -2500, 10);
        check(expectedTwo == 4, "independent reference formula projects 2 -> 4");
        two.endDrag(-2500, PITCH, DENSITY);
        int frames = settle(two, 4f, true, 200, "fast fling crosses two books");
        check(two.focus() == expectedTwo, "fast fling matches the reference projection");
        check(frames >= 2, "fast fling animates over multiple frames");

        // 右甩（手指向右，正值）= 向 0 号方向翻
        ShelfWaveScroller back = shelf(10, 5);
        int expectedBack = projectedLane(5, 1200, 10);
        check(expectedBack == 4, "rightward fling projects 5 -> 4");
        back.endDrag(1200, PITCH, DENSITY);
        settle(back, 4f, false, 200, "rightward fling goes back one book");
        check(back.focus() == expectedBack, "rightward fling matches the reference projection");

        // 端部强甩：硬 clamp，停在最后一本且不启动越界动画
        ShelfWaveScroller edge = shelf(10, 9);
        edge.endDrag(-8000, PITCH, DENSITY);
        check(!edge.isAnimating(), "outward fling at the last book stops immediately");
        near(edge.position(), 9, 0, "outward fling at the last book stays clamped");
    }

    // ------------------------------------------------------------------ beta04 阻尼：惯性适度、落点单调

    private static void modestInertiaAndMonotonicSnap() {
        // 2000px/s（6.67 本/秒）的快甩只比最近一本多带走一本：旧的 4.4 摩擦会落在 +2。
        ShelfWaveScroller fast = shelf(40, 3);
        fast.endDrag(-2000, PITCH, DENSITY);
        settle(fast, 4f, true, 400, "2000px/s fling carries only one book");
        check(fast.focus() == 4, "a 2000px/s fling lands one book ahead, not two");

        // 扫描 0..6000px/s：落点随速度单调不减，且位移不超过物理上限 speed/4.6 + 1 本。
        int previous = 20;
        for (int speed = 0; speed <= 6000; speed += 50) {
            ShelfWaveScroller scroller = shelf(40, 20);
            scroller.endDrag(-speed, PITCH, DENSITY);
            int guard = 0;
            while (scroller.isAnimating() && guard++ < 2000) scroller.advance(FRAME_MS);
            check(!scroller.isAnimating(), "sweep " + speed + "px/s settles");
            int lane = scroller.focus();
            check(lane >= previous, "snap lane never decreases with speed at " + speed + "px/s");
            check(lane - 20 <= (speed / PITCH) / 4.6 + 1.0, "inertia stays modest at " + speed + "px/s");
            check(lane == projectedLane(20, -speed, 40), "sweep lane matches the reference at " + speed + "px/s");
            previous = lane;
        }

        // 同样的单本吸附既要有动画，也要在1.2 秒内静止（更强的阻尼，没有拖尾）。
        ShelfWaveScroller snap = shelf(10, 3);
        snap.endDrag(-800, PITCH, DENSITY);
        int frames = settle(snap, 4f, true, 200, "one-book snap");
        check(frames * FRAME_MS <= 1200, "one-book snap rests within 1.2s, took " + frames * FRAME_MS + "ms");
    }

    // ------------------------------------------------------------------ 续跑修正（runway）

    private static void runwayCorrection() {
        // 0 号书、慢速左甩 150px/s = 0.5 本/秒：直接取整会停在 0，
        // 参考在 dart:22-28 用 speed/_omega 的跑道把目标推到 1。
        ShelfWaveScroller forward = shelf(10, 0);
        int expected = projectedLane(0, -150, 10);
        check(expected == 1, "reference runway correction projects 0 -> 1");
        forward.endDrag(-150, PITCH, DENSITY);
        check(forward.isAnimating(), "slow but directional fling animates");
        settle(forward, 1f, true, 1000, "runway correction forward");
        check(forward.focus() == 1, "runway correction advances instead of staying put");

        // 反向同理：9 号书、慢速右甩 150px/s，目标被推到 8
        ShelfWaveScroller backward = shelf(10, 9);
        int expectedBack = projectedLane(9, 150, 10);
        check(expectedBack == 8, "reference runway correction projects 9 -> 8");
        backward.endDrag(150, PITCH, DENSITY);
        settle(backward, 8f, false, 1000, "runway correction backward");
        check(backward.focus() == 8, "runway correction retreats instead of staying put");
    }

    // ------------------------------------------------------------------ 边界

    private static void releaseClampedAtEnds() {
        ShelfWaveScroller first = shelf(10, 0);
        first.endDrag(3000, PITCH, DENSITY);      // 手指右甩 = 想往 0 之前
        check(!first.isAnimating(), "outward fling at the first book stops immediately");
        near(first.position(), 0, 0, "first book stays clamped");

        ShelfWaveScroller single = new ShelfWaveScroller();
        single.setCount(1);
        single.setFocus(0);
        single.beginDrag(500);
        single.drag(0, PITCH, DENSITY);
        near(single.position(), 0, 0, "single-book shelf cannot be dragged");
        single.endDrag(-5000, PITCH, DENSITY);
        check(!single.isAnimating(), "single-book shelf never flings");
        near(single.position(), 0, 0, "single-book shelf stays at 0");

        ShelfWaveScroller none = new ShelfWaveScroller();
        none.setCount(0);
        none.beginDrag(100);
        none.drag(400, PITCH, DENSITY);
        none.endDrag(-2000, PITCH, DENSITY);
        none.cancelDrag();
        check(!none.isAnimating(), "empty shelf never animates");
        near(none.position(), 0, 0, "empty shelf has no position");
        check(none.focus() == 0, "empty shelf reports focus 0");
        check(!none.advance(FRAME_MS), "empty shelf advance is a no-op");
    }

    // ------------------------------------------------------------------ 取消拖动

    private static void cancelDrag() {
        ShelfWaveScroller scroller = shelf(10, 2);
        scroller.beginDrag(1000);
        scroller.drag(820, PITCH, DENSITY);
        near(scroller.position(), 2.6f, 1e-4f, "cancel setup reaches 2.6");
        scroller.cancelDrag();
        check(scroller.isAnimating(), "cancel starts a snap animation");
        settle(scroller, 3f, true, 400, "cancel from 2.6");
        check(scroller.focus() == 3, "cancel snaps to the nearest lane upwards");

        scroller.setFocus(2);
        scroller.beginDrag(1000);
        scroller.drag(880, PITCH, DENSITY);
        near(scroller.position(), 2.4f, 1e-4f, "cancel setup reaches 2.4");
        scroller.cancelDrag();
        settle(scroller, 2f, false, 400, "cancel from 2.4");
        check(scroller.focus() == 2, "cancel snaps to the nearest lane downwards");

        ShelfWaveScroller aligned = shelf(10, 3);
        aligned.cancelDrag();
        check(!aligned.isAnimating(), "cancel on a lane is a no-op");
        near(aligned.position(), 3, 0, "cancel on a lane keeps its position");

        // 动画途中取消：冻结在当前位置，再吸附到最近整本
        ShelfWaveScroller flying = shelf(10, 2);
        flying.endDrag(-2500, PITCH, DENSITY);
        flying.advance(FRAME_MS);
        flying.advance(FRAME_MS);
        flying.advance(FRAME_MS);
        float frozen = flying.position();
        check(frozen > 2f && frozen < 4f, "setup fling is mid-flight");
        flying.cancelDrag();
        float start = flying.position();
        near(start, frozen, 1e-4f, "cancel freezes at the current position");
        boolean increasing = frozen < Math.round(frozen);
        settle(flying, Math.round(frozen), increasing, 400, "cancel mid-flight");
        check(!flying.isAnimating(), "cancelled fling reaches rest");
        check(Math.abs(flying.position() - Math.round(flying.position())) < 1e-4f,
                "cancelled fling lands on an exact lane");
    }

    // ------------------------------------------------------------------ 退化与异常

    private static void degenerateCounts() {
        ShelfWaveScroller scroller = shelf(10, 2);
        scroller.beginDrag(1000);
        scroller.drag(880, PITCH, DENSITY);
        near(scroller.position(), 2.4f, 1e-4f, "NaN setup drag reaches 2.4");
        scroller.endDrag(Float.NaN, PITCH, DENSITY);
        check(scroller.isAnimating(), "NaN velocity is treated as a slow release");
        settle(scroller, 2f, false, 400, "NaN velocity release");

        scroller.beginDrag(1000);
        scroller.drag(880, PITCH, DENSITY);
        near(scroller.position(), 2.4f, 1e-4f, "infinite setup drag reaches 2.4");
        scroller.endDrag(Float.POSITIVE_INFINITY, PITCH, DENSITY);
        check(scroller.isAnimating(), "infinite velocity is treated as a slow release");
        settle(scroller, 2f, false, 400, "infinite velocity release");

        // advance 的 dt 为 0 / 负值时不能改变状态，也不能结束动画
        ShelfWaveScroller fling = shelf(10, 2);
        fling.endDrag(-2500, PITCH, DENSITY);
        float before = fling.position();
        check(fling.advance(0), "advance(0) while animating still reports animation");
        near(fling.position(), before, 0, "advance(0) does not move");
        check(fling.advance(-16), "negative dt is treated as 0");
        near(fling.position(), before, 0, "negative dt does not move");
        settle(fling, 4f, true, 200, "fling finishes after stunted frames");
        check(!fling.advance(FRAME_MS), "advance after rest keeps reporting false");

        // 一直拖到两端后松手：位置永远不会越界
        ShelfWaveScroller edge = shelf(3, 1);
        edge.beginDrag(0);
        edge.drag(-100000, PITCH, DENSITY);
        near(edge.position(), 2, 0, "huge drag clamps to the last book");
        edge.endDrag(-100000, PITCH, DENSITY);
        if (edge.isAnimating()) settle(edge, edge.focus(), edge.position() < edge.focus(), 400, "huge fling at edge");
        check(edge.position() >= 0 && edge.position() <= 2, "huge drag release stays in bounds");
    }

    // ------------------------------------------------------------------ 稳健性

    private static void robustness() {
        // pitch 变化（旋转/尺寸变化）时，同一位置的投影仍然按新 pitch 计算。
        // pitch=600、600px/s => 1.0 本/秒；投影 3+1/4.8=3.208 取整 3，跑道修正 ceil(3+1/13)=4
        ShelfWaveScroller scroller = shelf(10, 3);
        scroller.endDrag(-600, 600f, DENSITY);
        settle(scroller, 4f, true, 400, "different pitch");
        check(scroller.focus() == 4, "projection uses the pitch supplied at release");

        // pitch 很小（dp/px 混淆）时也不能越界：5000px/s、pitch=50 => 100 本/秒，投影 clamp 到最后一本
        ShelfWaveScroller tiny = shelf(10, 2);
        tiny.endDrag(-5000, 50f, 1f);
        check(!tiny.isAnimating(), "huge tiny-pitch fling at the end stops instead of overshooting");
        near(tiny.position(), 9f, 0f, "tiny pitch fling clamps at the last book");
    }
}
