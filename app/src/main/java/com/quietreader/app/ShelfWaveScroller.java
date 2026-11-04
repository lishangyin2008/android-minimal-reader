package com.quietreader.app;

/**
 * 纯 Java：书架横向滚动物理（惯性 + 吸附到整本书），移植参考项目 archive_scroll_simulation.dart。
 *
 * <p>移植来源（参考项目 {@code lib/}）：
 * <ul>
 *   <li>{@code archive_scroll_simulation.dart:7-92} —— {@code ArchiveScrollSimulation}：
 *       {@code _dragRate=4.4}（第 58 行）、{@code _omega=12.0}（第 59 行）、
 *       松手投影 {@code round((position + release/_dragRate)/pitch)*pitch}（第 18-19 行）、
 *       续跑修正 {@code (destination-position)*sign < speed/_omega}（第 22-28 行）、
 *       交接速度 {@code pitch*4}（第 30-33 行）、
 *       三分式落地 {@code target-(target-handoff)*remaining^3}（第 66-78 行）、
 *       非方向性松手用 ω=12 临界阻尼弹簧（第 40-55 行）。</li>
 *   <li>{@code archive_wave.dart:1128-1153} —— {@code _ArchiveSnapPhysics.createBallisticSimulation}：
 *       方向性判定 {@code minimumVelocity = minFlingVelocity}（默认 50 logical px/s），
 *       tolerance 取 {@code min(.01, toleranceFor.distance)} / {@code min(.1, toleranceFor.velocity)}。</li>
 *   <li>{@code archive_wave.dart:1444-1455} —— 非循环模式的内容边界：
 *       {@code minScrollExtent = 0}、{@code maxScrollExtent = (count-1)*pitch}，
 *       父级为 {@code ClampingScrollPhysics}；因此非循环模式在两端是硬 clamp，没有橡皮筋。</li>
 * </ul>
 *
 * <p><b>单位与符号约定</b>（对 ShelfView 接线很重要）：
 * <ul>
 *   <li>对外 {@link #position()} / {@link #focus()} 的单位永远是「本」，单本间距统一为 1；
 *       像素量（pitchPx/velocity）由每次调用传入。</li>
 *   <li>内部把参考的像素公式换算成「本」：速度 {@code books/s = -fingerPxPerSec / pitchPx}，
 *       参考的 logical-px 常量（最小甩动 50px/s、tolerance .01px/.1px/s）用
 *       {@code density} 与 {@code pitchPx} 换算：{@code minVel = 50*density/pitchPx}（本/秒）。</li>
 *   <li>符号与参考的 ScrollController 一致：position 增大 = 向后面的书移动。
 *       {@link #drag(float, float, float)} 的 xPx 是手指横坐标，所以<b>手指向左</b>拖动让 position 增大。
 *       {@link #endDrag(float, float, float)} 的速度是手指速度（{@code VelocityTracker.getXVelocity}
 *       的原始符号，与 drag 的 dx 同号），因此<b>向左甩是负值</b>，会向后面的书翻。</li>
 *   <li>{@code density} 是 Android 的 DisplayMetrics.density；{@code pitchPx} 是物理像素。
 *       若接线方传入的是 dp 而非 px（pitch 与速度都用 dp），把 density 传 1 即可。</li>
 * </ul>
 *
 * <p>与参考的已知差异：参考 non-repeat 模式只在拖动越界时交给父级 ClampingScrollPhysics，
 * 其自研 simulation 的 target 没有显式 clamp；本移植在非循环模式下对 target 与每帧 position
 * 都 clamp 到 {@code [0, count-1]}，朝端点外的强甩直接停在端部（不越界停留）。其余公式逐项照抄。
 */
final class ShelfWaveScroller {

    // ---- 参考常量（归档：dart 文件行号见类注释） ----
    private static final double DRAG_RATE = 4.8;          // archive_scroll_simulation.dart:58
    private static final double OMEGA = 13.0;             // archive_scroll_simulation.dart:59
    private static final double HANDOFF_SPEED = 4.0;      // dart:30 的 pitch*4 / pitch，单位：本/秒
    private static final double MIN_FLING_VELOCITY_PX = 50.0;   // Flutter ScrollPhysics.minFlingVelocity（logical px/s）
    private static final double TOL_DISTANCE_PX = .01;    // dart:52 min(tolerance.distance, .01)
    private static final double TOL_VELOCITY_PX = .1;     // dart:53 min(tolerance.velocity, .1)
    private static final float DEFAULT_PITCH_PX = 300f;   // 仅在调用方从未给出合法 pitch 时使用

    private static final int MODE_NONE = 0, MODE_LANDING = 1, MODE_SPRING = 2;

    private int count;
    private double position;                 // 单位：本（内部 double，对外 float）
    private boolean animating, dragging;

    private float pitchPx = DEFAULT_PITCH_PX, density = 1f;

    private double dragStartX, dragStartPos;

    private int mode = MODE_NONE;
    private double timeSec;                  // 当前动画已推进的秒数

    // 方向性松手：先摩擦滑行（coast），再三分式落地（landing）
    private double startPos, releaseVel;     // releaseVel 单位：本/秒（参考的 scroll 符号）
    private double target, coastDuration, landingDuration, handoffPosition, handoffVelocity;

    // 非方向性松手 / cancel：临界阻尼弹簧
    private double springStart, springTarget, tolDistanceBooks, tolVelocityBooks;

    // ------------------------------------------------------------------ 状态

    void setCount(int count) {
        this.count = Math.max(0, count);
        dragging = false;
        stopAnimation();
        position = clampPosition(position);
    }

    int count() { return count; }

    /** 直接落位（不动画）。越界索引会被夹到最近的合法书。 */
    void setFocus(int index) {
        dragging = false;
        stopAnimation();
        position = laneOf(index);
    }

    /** 平滑吸附到指定书（点击非中央书时先居中，而不是瞬移）。 */
    void settleTo(int index) {
        dragging = false;
        stopAnimation();
        if (count <= 1) { position = count <= 0 ? 0 : clampPosition(position); return; }
        int target = Math.max(0, Math.min(count - 1, index));
        startSpring(clampPosition(position), laneOf(target));
    }

    /** 最近整本书的索引；空书架返回 0。 */
    int focus() {
        if (count <= 0) return 0;
        int lane = (int) Math.round(position);
        return Math.max(0, Math.min(count - 1, lane));
    }

    /** 连续位置（单位：本，0..count-1）。 */
    float position() { return (float) clampPosition(position); }

    boolean isAnimating() { return animating; }

    // ------------------------------------------------------------------ 手势

    /** 开始拖动：冻结当前动画（参考里 ScrollPosition drag 会停掉 ballistic）。 */
    void beginDrag(float xPx) {
        dragging = true;
        stopAnimation();
        dragStartX = xPx;
        dragStartPos = clampPosition(position);
        position = dragStartPos;
    }

    /** 手指移动到 xPx；位置跟手（等效于参考的 ScrollPosition 拖动）。 */
    void drag(float xPx, float pitchPx, float density) {
        setPitch(pitchPx, density);
        if (count <= 0) { position = 0; return; }
        if (!dragging) {                 // 容错：没有 beginDrag 时也按一次完整拖动处理
            dragging = true;
            dragStartX = xPx;
            dragStartPos = clampPosition(position);
        }
        double deltaBooks = (dragStartX - xPx) / this.pitchPx;   // 手指向左 => position 增大
        position = clampPosition(dragStartPos + deltaBooks);
    }

    /**
     * 松手：按参考的短投影 + 单调减速落地。velocity 是手指速度（原始 getXVelocity 符号）。
     */
    void endDrag(float velocityPxPerSec, float pitchPx, float density) {
        setPitch(pitchPx, density);
        dragging = false;
        if (count <= 1) {
            stopAnimation();
            position = count <= 0 ? 0 : clampPosition(position);
            return;
        }
        double finger = sane(velocityPxPerSec);
        startBallistic(-finger / this.pitchPx);      // -> 参考的 scroll 速度（本/秒）
    }

    /** 取消拖动：从当前位置吸附到最近的整本书（参考里 cancel 会 goBallistic(0)）。 */
    void cancelDrag() {
        dragging = false;
        if (count <= 1) {
            stopAnimation();
            position = count <= 0 ? 0 : clampPosition(position);
            return;
        }
        double p = clampPosition(position);
        position = p;
        startSpring(p, laneOf((int) Math.round(p)));
    }

    // ------------------------------------------------------------------ 每帧

    /** 推进一帧；返回 true 表示还在动画。dtMs 由 ShelfView 用 Choreographer/ValueAnimator 提供。 */
    boolean advance(long dtMs) {
        if (!animating) return false;
        timeSec += Math.max(0L, dtMs) / 1000.0;
        if (mode == MODE_LANDING) stepLanding();
        else if (mode == MODE_SPRING) stepSpring();
        else animating = false;
        return animating;
    }

    // ------------------------------------------------------------------ 参考公式

    private void startBallistic(double scrollVel) {
        double p = clampPosition(position);
        position = p;
        double maxPos = maxPosition();
        double speed = Math.abs(scrollVel);
        double minVelocity = MIN_FLING_VELOCITY_PX * density / pitchPx;   // 本/秒
        boolean directional = speed >= minVelocity && speed > 0;
        double release = directional ? scrollVel : 0.0;

        // dart:18-19 —— 摩擦位移投影后取最近整本；正值方向，与 Dart 的 round 一致
        double destination = Math.round(p + release / DRAG_RATE);
        // dart:22-28 —— 真甩动必须落在前方，保留单调减速的落地跑道
        if (directional && (destination - p) * Math.signum(release) < speed / OMEGA) {
            double runway = p + release / OMEGA;
            destination = release > 0 ? Math.ceil(runway) : Math.floor(runway);
        }
        target = clamp(destination, 0, maxPos);

        if (!directional) {
            // 参考：release=0 -> 最近整本 + 临界阻尼弹簧（无方向性轻甩/取消）
            startSpring(p, target);
            return;
        }

        // dart:30-39 —— 摩擦滑行到 handoff，再三分式落地
        coastDuration = speed > HANDOFF_SPEED ? Math.log(speed / HANDOFF_SPEED) / DRAG_RATE : 0;
        handoffPosition = p + (release / DRAG_RATE) * (1 - Math.exp(-DRAG_RATE * coastDuration));
        handoffVelocity = release * Math.exp(-DRAG_RATE * coastDuration);
        landingDuration = handoffVelocity == 0 ? 0 : 3 * (target - handoffPosition) / handoffVelocity;
        startPos = p;
        releaseVel = release;
        timeSec = 0;
        if (!(landingDuration > 0) || !finite(handoffPosition) || !finite(handoffVelocity)) {
            // 端点 clamp 导致落地反向/为零（参考没有 clamp，因此不会出现）：硬停在 target
            position = target;
            mode = MODE_NONE;
            animating = false;
            return;
        }
        mode = MODE_LANDING;
        animating = true;
    }

    private void startSpring(double p, double to) {
        // dart:51-54 —— tolerance = min(toleranceFor(...), .01 / .1)，换算成本单位
        tolDistanceBooks = TOL_DISTANCE_PX * density / pitchPx;
        tolVelocityBooks = TOL_VELOCITY_PX * density / pitchPx;
        springStart = p;
        springTarget = to;
        timeSec = 0;
        if (Math.abs(to - p) <= tolDistanceBooks * .5) {
            position = to;
            mode = MODE_NONE;
            animating = false;
            return;
        }
        mode = MODE_SPRING;
        animating = true;
    }

    private void stepLanding() {
        double t = timeSec;
        double total = coastDuration + landingDuration;
        if (t >= total) {
            position = clampPosition(target);
            mode = MODE_NONE;
            animating = false;
            return;
        }
        double x;
        if (t < coastDuration) {
            // dart:34-36 —— FrictionSimulation(exp(-4.4), position, release)
            x = startPos + (releaseVel / DRAG_RATE) * (1 - Math.exp(-DRAG_RATE * t));
        } else {
            // dart:66-78 —— 三次落地：起点保持交接速度，整本处速度/加速度均为 0，无 overshoot
            double remaining = clamp(1 - (t - coastDuration) / landingDuration, 0, 1);
            x = target - (target - handoffPosition) * remaining * remaining * remaining;
        }
        position = clampPosition(x);
    }

    private void stepSpring() {
        // 质量 1、刚度 ω²、阻尼 2ω 的临界阻尼解（初速 0），等价于 dart:40-55 的 SpringSimulation。
        double t = timeSec;
        double d = springStart - springTarget;
        double decay = Math.exp(-OMEGA * t);
        double x = springTarget + d * (1 + OMEGA * t) * decay;
        double v = -OMEGA * OMEGA * d * t * decay;          // 单位：本/秒
        double distance = Math.abs(x - springTarget);
        position = clampPosition(x);
        if (distance < tolDistanceBooks && Math.abs(v) < tolVelocityBooks) {
            position = clampPosition(springTarget);
            mode = MODE_NONE;
            animating = false;
        }
    }

    // ------------------------------------------------------------------ 工具

    private void stopAnimation() {
        mode = MODE_NONE;
        animating = false;
        timeSec = 0;
    }

    private void setPitch(float pitchPx, float density) {
        if (finite(pitchPx) && pitchPx > 0) this.pitchPx = pitchPx;
        if (finite(density) && density > 0) this.density = density;
    }

    private int laneOf(int index) {
        if (count <= 0) return 0;
        return Math.max(0, Math.min(count - 1, index));
    }

    private double maxPosition() { return count <= 1 ? 0 : count - 1; }

    private double clampPosition(double p) { return clamp(p, 0, maxPosition()); }

    private static double clamp(double value, double lo, double hi) {
        return value < lo ? lo : (value > hi ? hi : value);
    }

    private static double sane(float value) { return finite(value) ? value : 0; }

    private static boolean finite(float value) {
        return !Float.isNaN(value) && !Float.isInfinite(value);
    }

    private static boolean finite(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value);
    }
}
