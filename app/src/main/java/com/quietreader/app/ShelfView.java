package com.quietreader.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.OvershootInterpolator;
import java.util.ArrayList;
import java.util.List;

/**
 * Horizontal row of upright spines. A pure drawing surface: the owner supplies the catalogue and
 * handles the two navigation outcomes. Dragging moves the shelf and settles the nearest book into
 * the centre slot; only a tap (or an accessibility click) actually opens a book.
 */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic view requires palette and interaction owner.
final class ShelfView extends View {
    interface Listener { void onOpen(long bookId); void onClose(); }

    private static final float SPINE_W = 46, GAP = 18, STRIDE = SPINE_W + GAP;
    private static final float TOP_FRACTION = .22f, BOTTOM_FRACTION = .12f;    private static final float SELECTED_GROW = 4;
    private static final float TITLE_SIZE = 15, TITLE_MIN = 9, TITLE_LINE_FACTOR = 1.35f;
    private static final float LABEL_SIZE = 10;
    private static final float CLOSE_DRAG = 60;
    private static final String EMPTY_HINT = "书架还是空的 · 点 + 导入";
    private static final String ELLIPSIS = "…";

    private final Palette colors;
    private final Listener listener;
    private final float density, touchSlop;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();
    private final Typeface serif = Typeface.create("serif", Typeface.NORMAL);
    private final Typeface sans = Typeface.create("sans-serif", Typeface.NORMAL);
    private final OvershootInterpolator snapEase = new OvershootInterpolator(.55f);
    private final List<Book> books = new ArrayList<>();
    private final StringBuilder scratch = new StringBuilder();

    private int selected = -1;
    private String[] labels = new String[0];
    private float baseTop, baseBottom;

    private final int normalTop, normalBottom, selectedTop, selectedBottom, creaseColor, shadowColor;
    private Shader normalShader, selectedShader;

    private ValueAnimator snap;
    private VelocityTracker velocity;
    private boolean tracking, verticalIntent;
    private int activePointer;
    private int pendingSelection = -1;   // selection committed when the settle animation lands
    private int crossedIndex = -1;       // last spine the drag crossed, for the ratchet tick
    private float downX, downY, dragStart, dragX, closePull;

    ShelfView(Context context, Palette colors, Listener listener) {
        super(context);
        this.colors = colors;
        this.listener = listener;
        this.density = getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        int normal = blend(colors.paper, colors.background, .52f);
        normalTop = normal;
        normalBottom = blend(normal, colors.ink, .06f);
        selectedTop = colors.paper;
        selectedBottom = blend(colors.paper, colors.ink, .05f);
        creaseColor = withAlpha(colors.ink, colors.dark ? 60 : 44);
        shadowColor = colors.dark ? 0x66000000 : 0x2e5a4a35;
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
        labels = new String[books.size()];
        for (int i = 0; i < books.size(); i++) {
            Book book = books.get(i);
            labels[i] = "《" + safe(book.title) + "》· " + safe(book.author);
        }
        selected = -1;
        for (int i = 0; i < books.size(); i++) {
            if (books.get(i).id == selectedId) { selected = i; break; }
        }
        if (selected < 0 && !books.isEmpty()) selected = 0;
        cancelSnap();
        releaseVelocity();
        tracking = false; verticalIntent = false;
        dragX = 0; closePull = 0; pendingSelection = -1; crossedIndex = -1;
        updateContentDescription();
        invalidate();
    }

    /** Called whenever the shelf becomes the visible surface: discard any half-finished gesture. */
    void onShown() {
        cancelSnap();
        releaseVelocity();
        tracking = false; verticalIntent = false;
        dragX = 0; closePull = 0; pendingSelection = -1; crossedIndex = -1;
        updateContentDescription();
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        computeBounds(h);
        if (h <= 0) { normalShader = null; selectedShader = null; return; }
        normalShader = new LinearGradient(0, baseTop, 0, baseBottom, normalTop, normalBottom,
                Shader.TileMode.CLAMP);
        selectedShader = new LinearGradient(0, baseTop - dp(SELECTED_GROW), 0, baseBottom + dp(SELECTED_GROW),
                selectedTop, selectedBottom, Shader.TileMode.CLAMP);
    }

    /** Spine band vertically centred, capped so a tablet does not stretch the spines into poles. */
    private void computeBounds(int h) {
        float span = Math.min(h * (1 - TOP_FRACTION - BOTTOM_FRACTION), dp(460));
        baseTop = h * .5f - span * .5f;
        baseBottom = h * .5f + span * .5f;
    }

    // ------------------------------------------------------------------ geometry
    // One source of truth for drawing, hit-testing, snapping and spineBounds(); nothing else may
    // recompute a spine position on its own.

    /** True when every spine fits on screen: the row is then centred as a whole. */
    private boolean shortRow() {
        return !books.isEmpty() && (books.size() - 1) * dp(STRIDE) <= getWidth() - dp(SPINE_W);
    }

    /** Horizontal offset that centres a short row as a whole; zero for a scrolling row. */
    private float rowShift(int selection) {
        if (!shortRow()) return 0f;
        return (selection - (books.size() - 1) * .5f) * dp(STRIDE);
    }

    /** Centre of the selected spine: view centre plus the drag offset plus the short-row shift. */
    private float rowCenterX(int w) {
        return w * .5f + dragX + rowShift(selected);
    }

    private float spineLeft(int index, int w, float centerX) {
        return centerX + (index - selected) * dp(STRIDE) - dp(SPINE_W) * .5f;
    }

    /**
     * Book spine rectangle in this view's coordinate space, using exactly the geometry {@link #drawSpine}
     * uses. Null when the book is unknown, the view has no size, or the spine is fully off screen.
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
        float left = spineLeft(index, w, rowCenterX(w));
        float grow = index == selected ? dp(SELECTED_GROW) : 0;
        RectF bounds = new RectF(left, baseTop - grow + closePull,
                left + dp(SPINE_W), baseBottom + grow + closePull);
        return bounds.right <= 0 || bounds.left >= w ? null : bounds;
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
        // A short row is centred as a whole; a long row scrolls so the chosen book sits in the middle.
        float centerX = rowCenterX(w);
        // Muted spines first so the chosen one stays on top of its neighbours.
        for (int i = 0; i < books.size(); i++) {
            if (i != selected) drawSpine(c, i, w, centerX);
        }
        if (selected >= 0 && selected < books.size()) {
            drawSpine(c, selected, w, centerX);
            drawLabel(c, w, baseBottom, centerX);
        }
    }

    private void drawEmpty(Canvas c, int w, int h) {
        text.setTypeface(sans); text.setTextAlign(Paint.Align.CENTER);
        text.setTextSize(dp(14)); text.setColor(colors.muted);
        c.drawText(EMPTY_HINT, w * .5f, h * .5f, text);
    }

    private void drawSpine(Canvas c, int index, int w, float centerX) {
        float left = spineLeft(index, w, centerX);
        if (left > w + dp(8) || left + dp(SPINE_W) < -dp(8)) return;
        boolean chosen = index == selected;
        float grow = chosen ? dp(SELECTED_GROW) : 0;
        float top = baseTop - grow + closePull;
        float bottom = baseBottom + grow + closePull;
        rect.set(left, top, left + dp(SPINE_W), bottom);
        float radius = dp(3);
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(chosen ? selectedShader : normalShader);
        if (fill.getShader() == null) fill.setColor(chosen ? selectedTop : normalTop);
        if (chosen) fill.setShadowLayer(dp(12), 0, dp(4), shadowColor);
        c.drawRoundRect(rect, radius, radius, fill);
        if (chosen) fill.clearShadowLayer();
        fill.setShader(null);
        if (chosen) {
            fill.setStyle(Paint.Style.STROKE); fill.setStrokeWidth(dp(1)); fill.setColor(colors.rim);
            c.drawRoundRect(rect, radius, radius, fill); fill.setStyle(Paint.Style.FILL);
        }
        // Hinge crease: one hairline, clipped to the rounded spine so it never leaks past the corner.
        c.save();
        path.reset(); path.addRoundRect(rect, radius, radius, Path.Direction.CW);
        c.clipPath(path);
        fill.setStrokeWidth(dp(1)); fill.setColor(creaseColor);
        float crease = left + dp(6);
        c.drawLine(crease, top + dp(8), crease, bottom - dp(8), fill);
        if (chosen) {
            fill.setColor(withAlpha(0xffffff, colors.dark ? 18 : 96));
            c.drawLine(crease + dp(1), top + dp(8), crease + dp(1), bottom - dp(8), fill);
        }
        c.restore();
        drawVerticalTitle(c, left, top, bottom, chosen, index);
    }

    /** Title read top to bottom. Long titles shrink to 9dp, then lose glyphs to an ellipsis. */
    private void drawVerticalTitle(Canvas c, float left, float top, float bottom, boolean chosen, int index) {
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
        float x = left + dp(SPINE_W) * .5f;
        for (int i = 0; i < count; i++) {
            float baseline = firstCenter + step * i + size * .35f;
            if (i == count - 1 && count < length) c.drawText(ELLIPSIS, x, baseline, text);
            else c.drawText(title, i, i + 1, x, baseline, text);
        }
    }

    /** One line of 10dp text under the chosen spine: 《书名》· 作者. */
    private void drawLabel(Canvas c, int w, float baseBottom, float centerX) {
        if (selected < 0 || selected >= labels.length) return;
        String label = labels[selected];
        if (label == null || label.isEmpty()) return;
        text.setTypeface(sans); text.setTextSize(dp(LABEL_SIZE)); text.setColor(colors.muted);
        float baseline = Math.min(baseBottom + dp(SELECTED_GROW) + dp(16) + closePull, getHeight() - dp(8));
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
            cancelSnap();
            releaseVelocity();
            pendingSelection = -1;
            tracking = true; verticalIntent = false;
            activePointer = event.getPointerId(0);
            downX = event.getX(); downY = event.getY();
            dragStart = dragX; closePull = 0;
            crossedIndex = nearestIndex(dragX);
            trackVelocity(event);
            return true;
        }
        if (!tracking) return true;
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            // A second finger abandons the gesture: never guess which book was meant, but still settle.
            absorbGesture();
            return true;
        }
        int index = event.findPointerIndex(activePointer);
        if (index < 0) { absorbGesture(); return true; }
        trackVelocity(event);
        float dx = event.getX(index) - downX, dy = event.getY(index) - downY;
        if (action == MotionEvent.ACTION_MOVE) {
            if (!verticalIntent && dy > Math.abs(dx) * 1.2f && dy > 0) verticalIntent = true;
            if (verticalIntent) closePull = Math.min(dp(24), Math.max(0, dy * .35f));
            else { dragX = damp(dragStart + dx); ratchet(); }
            invalidate();
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            boolean tap = Math.max(Math.abs(dx), Math.abs(dy)) <= touchSlop;
            boolean close = verticalIntent && dy > dp(CLOSE_DRAG) && dy > Math.abs(dx) * 1.2f;
            tracking = false; closePull = 0;
            float velocityX = releaseVelocity();
            if (close) { dragX = dragStart; invalidate(); listener.onClose(); return true; }
            if (tap) { resetDrag(); tapAt(downX, downY); return true; }
            // Fling projection: the row coasts to where the release velocity would carry it.
            float projected = dragX + velocityX * .12f;
            snapTo(nearestIndex(projected));
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) { absorbGesture(); return true; }
        return true;
    }

    /** Gear ratchet: every spine the drag crosses ticks; a short row also moves the highlight live. */
    private void ratchet() {
        int nearest = nearestIndex(dragX);
        if (nearest == crossedIndex) return;
        crossedIndex = nearest;
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        if (shortRow() && nearest >= 0 && nearest != selected) select(nearest);
    }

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

    /** A tap opens the book under the finger, or the centred one when the backdrop was hit. */
    private void tapAt(float x, float y) {
        int hit = bookAt(x, y);
        if (hit >= 0) {
            if (hit != selected) select(hit);
            listener.onOpen(books.get(hit).id);
        } else {
            performClick();
        }
    }

    private int bookAt(float x, float y) {
        int w = getWidth();
        if (books.isEmpty() || w <= 0) return -1;
        computeBounds(getHeight());
        float centerX = rowCenterX(w);
        for (int i = 0; i < books.size(); i++) {
            float left = spineLeft(i, w, centerX);
            float grow = i == selected ? dp(SELECTED_GROW) : 0;
            if (x >= left && x <= left + dp(SPINE_W)
                    && y >= baseTop - grow && y <= baseBottom + grow) return i;
        }
        return -1;
    }

    /** Past the first or last book the shelf rubber-bands instead of sliding away. */
    private float damp(float candidate) {
        if (books.isEmpty()) return 0;
        float stride = dp(STRIDE);
        float max, min;
        if (shortRow()) {
            // A fully visible row has no scroll range of its own: bound the give symmetrically.
            float limit = (books.size() - 1) * .5f * stride;
            max = limit; min = -limit;
        } else {
            max = selected * stride;
            min = -(books.size() - 1 - selected) * stride;
        }
        if (candidate > max) return max + (candidate - max) * .35f;
        if (candidate < min) return min + (candidate - min) * .35f;
        return candidate;
    }

    /** Index of the spine nearest the centre slot for a given drag offset (projection allowed). */
    private int nearestIndex(float dragOffset) {
        if (books.isEmpty()) return -1;
        float stride = dp(STRIDE);
        float offset = dragOffset + rowShift(selected);
        int best = selected;
        float bestDistance = Math.abs(offset);
        for (int i = 0; i < books.size(); i++) {
            float distance = Math.abs(offset + (i - selected) * stride);
            if (distance < bestDistance) { bestDistance = distance; best = i; }
        }
        return best;
    }

    /**
     * Slides the row onto {@code target}: the drag offset animates to the value that keeps the row in
     * place when the selection commits there, and a small overshoot gives the ratchet its click.
     * The selection is committed on landing, so cancelling mid-flight leaves the row where it was.
     */
    private void snapTo(int target) {
        cancelSnap();
        if (books.isEmpty()) { dragX = 0; invalidate(); return; }
        target = Math.max(0, Math.min(books.size() - 1, target));
        // Landing offset: after committing `target` the row must not jump, so solve for the drag value.
        float to = shortRow() ? 0f
                : (selected - target) * dp(STRIDE) + rowShift(target) - rowShift(selected);
        pendingSelection = target;
        float distance = Math.abs(to - dragX);
        if (distance < .5f) {
            dragX = 0;
            commitSelection();
            invalidate();
            return;
        }
        final ValueAnimator animator = ValueAnimator.ofFloat(dragX, to);
        animator.setDuration(Math.min(280L, 160L + (long) (distance / dp(STRIDE) * 120f)));
        animator.setInterpolator(snapEase);
        crossedIndex = nearestIndex(dragX);
        animator.addUpdateListener(a -> {
            dragX = (float) a.getAnimatedValue();
            // A fling that sails over other spines ticks once per spine; the landing tap is the last one.
            int nearest = nearestIndex(dragX);
            if (nearest != crossedIndex) {
                crossedIndex = nearest;
                if (nearest != pendingSelection) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            invalidate();
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (snap != animator) return;
                snap = null;
                dragX = 0;
                commitSelection();
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            }
        });
        snap = animator;
        animator.start();
    }

    private void commitSelection() {
        int target = pendingSelection;
        pendingSelection = -1;
        if (target >= 0 && target < books.size() && target != selected) select(target);
    }

    private void select(int index) {
        if (index < 0 || index >= books.size()) return;
        selected = index;
        updateContentDescription();
        invalidate();
    }

    /** Abandons a gesture without an opinion: still snaps onto the nearest book, never between two. */
    private void absorbGesture() {
        tracking = false; verticalIntent = false; closePull = 0;
        releaseVelocity();
        if (books.isEmpty()) { dragX = 0; cancelSnap(); invalidate(); return; }
        snapTo(nearestIndex(dragX));
    }

    private void resetDrag() {
        dragX = 0; closePull = 0;
        pendingSelection = -1;
        releaseVelocity();
        cancelSnap();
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
        select(target);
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
        super.onDetachedFromWindow();
    }
}
