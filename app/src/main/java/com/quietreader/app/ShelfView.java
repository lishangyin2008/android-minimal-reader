package com.quietreader.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.DecelerateInterpolator;
import java.util.ArrayList;
import java.util.List;

/**
 * Horizontal row of upright spines with variable width. A pure drawing surface: the owner supplies
 * the catalogue and handles the two navigation outcomes. The row position is a fractional "scroll"
 * along the cumulative centre stops of {@link ShelfGeometry}; the book nearest the centre rises
 * continuously with it. A tap on the centred, settled book opens it; any other tap only centres it.
 */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic view requires palette and interaction owner.
final class ShelfView extends View {
    interface Listener { void onOpen(long bookId); void onClose(); }

    private static final float GAP = 16, RAISE = 18, DEPTH = 14, RUBBER = 36;
    private static final float TOP_FRACTION = .22f, BOTTOM_FRACTION = .12f;
    private static final float TITLE_SIZE = 15, TITLE_MIN = 9, TITLE_LINE_FACTOR = 1.35f;
    private static final float LABEL_SIZE = 10;
    private static final float FLING_SECONDS = .12f, MAX_VELOCITY = 3500;
    private static final String EMPTY_HINT = "书架还是空的 · 点 + 导入";
    private static final String ELLIPSIS = "…";

    private final Palette colors;
    private final Listener listener;
    private final float density;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final Typeface serif = Typeface.create("serif", Typeface.NORMAL);
    private final Typeface sans = Typeface.create("sans-serif", Typeface.NORMAL);
    private final DecelerateInterpolator settleEase = new DecelerateInterpolator(1.6f);
    private final List<Book> books = new ArrayList<>();
    private final StringBuilder scratch = new StringBuilder();
    private final ShelfGeometry geo = new ShelfGeometry();
    private final ShelfGesture gesture;
    private final float[] poly = new float[12], box = new float[4];

    private String[] labels = new String[0];
    private float baseTop, baseBottom;
    private final int normalFront, selectedFront, creaseColor, shadowRgb;

    private ValueAnimator snap;
    private VelocityTracker velocity;
    private boolean tracking, wasSettled;
    private int activePointer, selected = -1;
    private int snapTarget = -1;         // stop the running settle will land on
    private int crossedIndex = -1;       // last spine the row crossed, for the ratchet tick
    private float scroll, dragStartScroll, closePull, downX, downY;

    ShelfView(Context context, Palette colors, Listener listener) {
        super(context);
        this.colors = colors;
        this.listener = listener;
        this.density = getResources().getDisplayMetrics().density;
        this.gesture = new ShelfGesture(ViewConfiguration.get(context).getScaledTouchSlop(), density);
        normalFront = blend(colors.paper, colors.background, .52f);
        selectedFront = colors.paper;
        creaseColor = withAlpha(colors.ink, colors.dark ? 60 : 44);
        shadowRgb = colors.dark ? 0x000000 : 0x5a4a35;
        text.setTypeface(sans);
        updateContentDescription();
        setClickable(true);
        setFocusable(true);
        setHapticFeedbackEnabled(true);
    }

    private float dp(float value) { return value * density; }

    /** Drives one book row from the catalogue; selection falls back to the first book if the id is gone. */
    void setBooks(List<Book> source, long selectedId) {
        books.clear();
        if (source != null) books.addAll(source);
        int n = books.size();
        labels = new String[n];
        float[] widths = new float[n];
        selected = -1;
        for (int i = 0; i < n; i++) {
            Book book = books.get(i);
            labels[i] = "《" + safe(book.title) + "》· " + safe(book.author);
            widths[i] = dp(SpineMetrics.shelfWidthDp(SpineMetrics.normalized(book.chars)));
            if (book.id == selectedId) selected = i;
        }
        if (selected < 0 && n > 0) selected = 0;
        geo.set(widths, n, dp(GAP), dp(DEPTH));
        resetInteraction();
    }

    /** Called whenever the shelf becomes the visible surface: discard any half-finished gesture. */
    void onShown() { resetInteraction(); }

    /** Cancels every stale callback and lands deterministically on the selected stop. */
    private void resetInteraction() {
        cancelSnap();
        releaseVelocity();
        tracking = false; wasSettled = false;
        gesture.cancel();
        closePull = 0; snapTarget = -1;
        scroll = selected >= 0 && selected < geo.count() ? geo.stop(selected) : 0f;
        crossedIndex = selected;
        updateContentDescription();
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        computeBounds(h);
        // Resize or rotation: abandon the gesture and land on the nearest stop without animating.
        cancelSnap();
        releaseVelocity();
        tracking = false;
        gesture.cancel();
        closePull = 0; snapTarget = -1;
        int index = geo.nearest(scroll);
        if (index >= 0) { scroll = geo.stop(index); selected = index; }
        crossedIndex = selected;
        updateContentDescription();
    }

    /** Spine band vertically centred, capped so a tablet does not stretch the spines into poles. */
    private void computeBounds(int h) {
        float span = Math.min(h * (1 - TOP_FRACTION - BOTTOM_FRACTION), dp(460));
        baseTop = h * .5f - span * .5f;
        baseBottom = h * .5f + span * .5f;
    }

    // ------------------------------------------------------------------ geometry
    // One source of truth: ShelfGeometry.silhouette feeds drawing, hit-testing and spineBounds().

    private float lift(int index) { return geo.weight(index, scroll) * dp(RAISE); }

    private void shape(int index, float[] out) {
        geo.silhouette(index, scroll, getWidth() * .5f, baseTop + closePull, baseBottom + closePull,
                lift(index), out);
    }

    /**
     * Book silhouette bounds in this view's coordinate space, from the same polygon that is drawn
     * and hit-tested. Null when the book is unknown, the view has no size, or it is fully off screen.
     */
    android.graphics.RectF spineBounds(long bookId) {
        int w = getWidth();
        if (books.isEmpty() || w <= 0 || getHeight() <= 0) return null;
        int index = -1;
        for (int i = 0; i < books.size(); i++) {
            if (books.get(i).id == bookId) { index = i; break; }
        }
        if (index < 0) return null;
        computeBounds(getHeight());
        float[] p = new float[12], b = new float[4];
        shape(index, p);
        ShelfGeometry.bounds(p, b);
        return b[2] <= 0 || b[0] >= w ? null : new RectF(b[0], b[1], b[2], b[3]);
    }

    private static String safe(String value) { return value == null ? "" : value; }

    private static int blend(int from, int to, float amount) {
        float t = Math.max(0, Math.min(1, amount));
        int a = Math.round((from >>> 24) + ((to >>> 24) - (from >>> 24)) * t);
        int r = Math.round(((from >> 16) & 0xff) + (((to >> 16) & 0xff) - ((from >> 16) & 0xff)) * t);
        int g = Math.round(((from >> 8) & 0xff) + (((to >> 8) & 0xff) - ((from >> 8) & 0xff)) * t);
        int b = Math.round((from & 0xff) + ((to & 0xff) - (from & 0xff)) * t);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int withAlpha(int color, int alpha) {
        return (Math.max(0, Math.min(255, alpha)) << 24) | (color & 0xffffff);
    }

    private void updateContentDescription() {
        scratch.setLength(0);
        scratch.append("书架，共 ").append(books.size()).append(" 本");
        if (selected >= 0 && selected < books.size()) {
            scratch.append("，当前《").append(safe(books.get(selected).title)).append('》');
        }
        setContentDescription(scratch.toString());
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (books.isEmpty()) { drawEmpty(c, w, h); return; }
        computeBounds(h);
        int front = geo.nearest(scroll);
        // Muted spines first so the raised one stays on top of its neighbours.
        for (int i = 0; i < books.size(); i++) {
            if (i != front) drawSpine(c, i, w);
        }
        if (front >= 0) {
            drawSpine(c, front, w);
            drawLabel(c, w, front);
        }
    }

    private void drawEmpty(Canvas c, int w, int h) {
        text.setTypeface(sans); text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(dp(14)); text.setColor(colors.muted);
        c.drawText(EMPTY_HINT, w * .5f, h * .5f, text);
    }

    private void drawSpine(Canvas c, int index, int w) {
        shape(index, poly);
        ShelfGeometry.bounds(poly, box);
        if (box[2] < -dp(8) || box[0] > w + dp(8)) return;
        float weight = geo.weight(index, scroll);
        float x0 = poly[0], x1 = poly[2], bottom = poly[1], top = poly[11];
        float dx = geo.depthX(), dy = geo.depthY();
        // Contact shadow stays on the shelf line and widens/darkens as the volume rises.
        float lift = weight * dp(RAISE);
        float baseY = bottom + lift;
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(withAlpha(shadowRgb, Math.round((colors.dark ? 70 : 34) * (.45f + .55f * weight))));
        rect.set(x0 - dp(2), baseY + dy - dp(2) * (1 + weight), x1 + dx + dp(2) + dp(4) * weight,
                baseY + dp(3) + dp(3) * weight);
        c.drawOval(rect, fill);

        int frontColor = blend(normalFront, selectedFront, weight);
        // Side (right) face, darker.
        fill.setColor(blend(frontColor, colors.ink, colors.dark ? .30f : .17f));
        path.reset();
        path.moveTo(x1, bottom); path.lineTo(x1 + dx, bottom + dy);
        path.lineTo(x1 + dx, top + dy); path.lineTo(x1, top); path.close();
        c.drawPath(path, fill);
        // Top face, lighter.
        fill.setColor(blend(frontColor, 0xffffffff, colors.dark ? .10f : .45f));
        path.reset();
        path.moveTo(x0, top); path.lineTo(x1, top);
        path.lineTo(x1 + dx, top + dy); path.lineTo(x0 + dx, top + dy); path.close();
        c.drawPath(path, fill);
        // Front face.
        fill.setColor(frontColor);
        rect.set(x0, top, x1, bottom);
        c.drawRect(rect, fill);
        // Brightness: a little extra light on the raised book, restrained.
        if (weight > .01f) {
            fill.setColor(withAlpha(0xffffff, Math.round(weight * (colors.dark ? 10 : 36))));
            c.drawRect(rect, fill);
        }
        // Silhouette outline from the same vertices.
        fill.setStyle(Paint.Style.STROKE); fill.setStrokeWidth(dp(1));
        fill.setColor(withAlpha(colors.rim, Math.round(70 + 150 * weight)));
        path.reset();
        path.moveTo(poly[0], poly[1]);
        for (int k = 2; k < 12; k += 2) path.lineTo(poly[k], poly[k + 1]);
        path.close();
        c.drawPath(path, fill);
        // Hinge crease: one hairline near the left of the front face.
        fill.setColor(creaseColor);
        float crease = x0 + Math.min(dp(6), (x1 - x0) * .2f);
        c.drawLine(crease, top + dp(8), crease, bottom - dp(8), fill);
        fill.setStyle(Paint.Style.FILL);
        drawVerticalTitle(c, x0, x1, top, bottom, weight > .5f, index);
    }

    /** Title read top to bottom. Long titles shrink to 9dp, then lose glyphs to an ellipsis. */
    private void drawVerticalTitle(Canvas c, float x0, float x1, float top, float bottom, boolean chosen, int index) {
        String title = safe(books.get(index).title);
        int length = title.length();
        if (length == 0) return;
        float bandTop = top + dp(12), bandBottom = bottom - dp(10);
        float band = Math.max(dp(24), bandBottom - bandTop);
        float size = Math.min(dp(TITLE_SIZE), band / (length * TITLE_LINE_FACTOR));
        if (size < dp(TITLE_MIN)) size = dp(TITLE_MIN);
        int count = Math.min(length, Math.max(1, (int) (band / (size * TITLE_LINE_FACTOR))));
        float step = Math.min(dp(24), band / Math.max(1, count));
        float block = step * (count - 1);
        float firstCenter = (bandTop + bandBottom) * .5f - block * .5f;
        text.setTypeface(serif); text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(size); text.setColor(chosen ? colors.ink : colors.muted);
        float x = (x0 + x1) * .5f;
        for (int i = 0; i < count; i++) {
            float baseline = firstCenter + step * i + size * .35f;
            if (i == count - 1 && count < length) c.drawText(ELLIPSIS, x, baseline, text);
            else c.drawText(title, i, i + 1, x, baseline, text);
        }
    }

    /** One line of 10dp text under the raised spine: 《书名》· 作者. */
    private void drawLabel(Canvas c, int w, int front) {
        if (front < 0 || front >= labels.length) return;
        String label = labels[front];
        if (label == null || label.isEmpty()) return;
        text.setTypeface(sans); text.setTextSize(dp(LABEL_SIZE)); text.setColor(colors.muted);
        float baseline = Math.min(baseBottom + dp(16) + closePull, getHeight() - dp(8));
        float centerX = geo.frontCenterX(front, scroll, w * .5f);
        float maxWidth = w - dp(24);
        text.setTextAlign(Paint.Align.CENTER);
        if (text.measureText(label) <= maxWidth) { c.drawText(label, centerX, baseline, text); return; }
        int count = Math.min(label.length(),
                text.breakText(label, true, Math.max(dp(10), maxWidth - dp(10)), null));
        count = Math.max(1, count);
        float used = text.measureText(label, 0, count);
        float ellipsis = text.measureText(ELLIPSIS);
        float start = centerX - (used + ellipsis) * .5f;
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText(label, 0, count, start, baseline, text);
        c.drawText(ELLIPSIS, start + used, baseline, text);
    }

    // ------------------------------------------------------------------ gestures

    @android.annotation.SuppressLint("ClickableViewAccessibility") // Taps are mirrored by performClick and accessibility actions.
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (books.isEmpty()) return true;
            // A new DOWN supersedes everything: stale callbacks die, and a tap that lands while the
            // row is still settling may only re-centre, never open.
            boolean settled = snap == null && !tracking && atStop();
            cancelSnap();
            releaseVelocity();
            computeBounds(getHeight());
            wasSettled = settled;
            tracking = !books.isEmpty();
            snapTarget = -1; closePull = 0;
            activePointer = event.getPointerId(0);
            downX = event.getX(); downY = event.getY();
            dragStartScroll = scroll;
            crossedIndex = geo.nearest(scroll);
            gesture.begin(downX, downY);
            trackVelocity(event);
            return true;
        }
        if (!tracking) return true;
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_CANCEL) {
            absorbGesture();
            return true;
        }
        int index = event.findPointerIndex(activePointer);
        if (index < 0) { absorbGesture(); return true; }
        trackVelocity(event);
        float x = event.getX(index), y = event.getY(index);
        if (action == MotionEvent.ACTION_MOVE) {
            ShelfGesture.State state = gesture.move(x, y);
            if (state == ShelfGesture.State.HORIZONTAL) {
                scroll = geo.rubber(dragStartScroll - gesture.horizontalTravel(x), dp(RUBBER));
                trackSelection();
            } else if (state == ShelfGesture.State.VERTICAL_CLOSE) {
                closePull = Math.min(dp(24), Math.max(0f, gesture.dy() * .35f));
            }
            invalidate();
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            move(x, y);
            tracking = false;
            float velocityX = releaseVelocity();
            ShelfGesture.State state = gesture.state();
            boolean close = gesture.shouldClose(), tap = gesture.isTap();
            gesture.cancel();
            closePull = 0;
            if (close) { settleTo(geo.nearest(scroll)); invalidate(); listener.onClose(); return true; }
            if (tap) { tapAt(downX, downY); return true; }
            if (state == ShelfGesture.State.HORIZONTAL) {
                settleTo(geo.flingTarget(scroll, velocityX, dp(MAX_VELOCITY), FLING_SECONDS));
            } else {
                settleTo(geo.nearest(scroll));
            }
            return true;
        }
        return true;
    }

    private void move(float x, float y) { gesture.move(x, y); }

    private void trackVelocity(MotionEvent event) {
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(event);
    }

    /** Recycles the tracker and returns the last horizontal velocity in px/s (0 when unknown). */
    private float releaseVelocity() {
        if (velocity == null) return 0f;
        velocity.computeCurrentVelocity(1000);
        float vx = velocity.getXVelocity(activePointer);
        velocity.recycle();
        velocity = null;
        if (Float.isNaN(vx) || Float.isInfinite(vx)) return 0f;
        return Math.max(-8000f, Math.min(8000f, vx));
    }

    /** The settled, centred book opens; any other book (or a tap mid-settle) only centres. */
    private void tapAt(float x, float y) {
        int hit = bookAt(x, y);
        int centred = geo.nearest(scroll);
        if (hit < 0 || centred < 0) { settleTo(centred); return; }
        if (ShelfTapPolicy.shouldOpen(hit, centred, wasSettled)) {
            settleTo(hit);
            listener.onOpen(books.get(hit).id);
        } else {
            settleTo(hit);
        }
    }

    /** Hit test against the drawn silhouettes; the raised (nearest) book wins overlaps. */
    private int bookAt(float x, float y) {
        if (books.isEmpty() || getWidth() <= 0) return -1;
        int front = geo.nearest(scroll);
        shape(front, poly);
        if (ShelfGeometry.contains(poly, x, y)) return front;
        for (int i = 0; i < books.size(); i++) {
            if (i == front) continue;
            shape(i, poly);
            if (ShelfGeometry.contains(poly, x, y)) return i;
        }
        return -1;
    }

    private boolean atStop() {
        int index = geo.nearest(scroll);
        return index >= 0 && Math.abs(scroll - geo.stop(index)) < .5f;
    }

    /** Gear ratchet: every spine the row crosses ticks, and selection follows the nearest stop. */
    private void trackSelection() {
        int nearest = geo.nearest(scroll);
        if (nearest < 0 || nearest == crossedIndex) return;
        crossedIndex = nearest;
        if (nearest != snapTarget) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        select(nearest);
    }

    /**
     * Slides the row monotonically onto a stop. The selection follows the nearest stop while moving;
     * the landing is exact, with no positional overshoot.
     */
    private void settleTo(int target) {
        cancelSnap();
        if (books.isEmpty() || target < 0) { scroll = 0f; snapTarget = -1; invalidate(); return; }
        target = Math.max(0, Math.min(books.size() - 1, target));
        final int landing = target;
        final float to = geo.stop(landing), from = scroll;
        snapTarget = landing;
        float distance = Math.abs(to - from);
        if (distance < .5f) { land(landing); return; }
        final ValueAnimator animator = ValueAnimator.ofFloat(from, to);
        animator.setDuration(Math.min(320L, 170L + (long) (distance / dp(60) * 55f)));
        animator.setInterpolator(settleEase);
        animator.addUpdateListener(a -> {
            if (snap != a) return;
            scroll = (float) a.getAnimatedValue();
            trackSelection();
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (snap != animator) return;   // cancelled or superseded: stale callback
                snap = null;
                land(landing);
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            }
        });
        snap = animator;
        animator.start();
    }

    private void land(int index) {
        scroll = geo.stop(index);
        snapTarget = -1;
        crossedIndex = index;
        select(index);
        invalidate();
    }

    private void select(int index) {
        if (index < 0 || index >= books.size() || index == selected) return;
        selected = index;
        updateContentDescription();
        invalidate();
    }

    /** Abandons a gesture without an opinion: still settles onto the nearest book, never between two. */
    private void absorbGesture() {
        tracking = false; closePull = 0;
        gesture.cancel();
        releaseVelocity();
        settleTo(geo.nearest(scroll));
        invalidate();
    }

    private void cancelSnap() {
        if (snap != null) { ValueAnimator old = snap; snap = null; old.cancel(); }
    }

    // ------------------------------------------------------------- accessibility

    @Override public boolean performClick() {
        super.performClick();
        if (selected >= 0 && selected < books.size()) listener.onOpen(books.get(selected).id);
        return true;
    }

    private boolean moveSelection(int delta) {
        if (books.isEmpty()) return false;
        int target = Math.max(0, Math.min(books.size() - 1, selected + delta));
        if (target == selected) return false;
        cancelSnap();
        land(target);
        return true;
    }

    private String currentTitle() {
        return selected >= 0 && selected < books.size() ? safe(books.get(selected).title) : "";
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.HorizontalScrollView");
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_CLICK, "打开《" + currentTitle() + "》"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, "下一本"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, "上一本"));
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_CLICK) return performClick();
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return moveSelection(1);
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return moveSelection(-1);
        return super.performAccessibilityAction(action, arguments);
    }

    @Override protected void onDetachedFromWindow() {
        cancelSnap();
        releaseVelocity();
        tracking = false;
        gesture.cancel();
        super.onDetachedFromWindow();
    }
}
