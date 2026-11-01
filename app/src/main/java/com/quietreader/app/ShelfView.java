package com.quietreader.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The archive shelf: a horizontal bank of standing books laid out and drawn by
 * {@link ShelfWaveModel}/{@link ShelfWaveRenderer}, which port the reference project's
 * geometry and motion. {@link ShelfWaveScroller} owns the fling/snap physics, {@link ShelfGesture}
 * the direction lock, and {@link ShelfTapPolicy} the "centre first, open when settled" rule.
 */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic view requires palette and interaction owner.
final class ShelfView extends View {
    interface Listener { void onOpen(long bookId); void onClose(); }

    /** Cover bitmaps are generated once per book and cached; sized for the pulled-forward cover. */
    private static final int COVER_PX = 512;
    private static final float LABEL_SIZE_DP = 10f;
    private static final String ELLIPSIS = "…";
    private static final String EMPTY_HINT = "书架还是空的 · 点 + 导入";

    private final Palette colors;
    private final Listener listener;
    private final float density, touchSlop;
    private final List<Book> books = new ArrayList<>();
    private final ShelfWaveModel model = new ShelfWaveModel();
    private final ShelfWaveRenderer renderer;
    private final ShelfWaveScroller scroller = new ShelfWaveScroller();
    private final ShelfGesture gesture;
    private final Map<Long, Bitmap> covers = new HashMap<>();
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface sans = Typeface.create("sans-serif", Typeface.NORMAL);
    private final RectF scratch = new RectF();
    private final StringBuilder scratchText = new StringBuilder();
    private final ShelfWaveRenderer.CoverSource coverSource = this::coverFor;

    private VelocityTracker velocity;
    private int activePointer = -1, lastTick = -1;
    private boolean tracking, wasSettled;
    private float downX, downY, closePull;
    private long lastFrameNanos;

    /** Advances the scroller on the UI thread; one instance, reused. */
    private final Runnable frame = new Runnable() {
        @Override public void run() {
            long now = System.nanoTime();
            long dtMs = lastFrameNanos == 0L ? 16L : Math.max(1L, (now - lastFrameNanos) / 1_000_000L);
            lastFrameNanos = now;
            boolean more = scroller.advance(dtMs);
            tickSelection(more);
            invalidate();
            if (more) postOnAnimation(this); else lastFrameNanos = 0L;
        }
    };

    ShelfView(Context context, Palette colors, Listener listener) {
        super(context);
        this.colors = colors;
        this.listener = listener;
        this.density = getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        this.renderer = new ShelfWaveRenderer(colors);
        this.gesture = new ShelfGesture(touchSlop, density);
        labelPaint.setTypeface(sans);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        setClickable(true);
        setFocusable(true);
        setHapticFeedbackEnabled(true);
        updateContentDescription();
    }

    private float dp(float value) { return value * density; }

    // ------------------------------------------------------------------ catalogue

    void setBooks(List<Book> source, long selectedId) {
        books.clear();
        if (source != null) books.addAll(source);
        int selected = 0;
        for (int i = 0; i < books.size(); i++) {
            if (books.get(i).id == selectedId) { selected = i; break; }
        }
        // Drop cached covers for books that left the shelf (API 23: no Collection.removeIf).
        if (covers.size() > books.size()) {
            java.util.Iterator<Long> iterator = covers.keySet().iterator();
            while (iterator.hasNext()) {
                long id = iterator.next();
                boolean present = false;
                for (Book book : books) {
                    if (book.id == id) { present = true; break; }
                }
                if (!present) iterator.remove();
            }
        }
        model.configure(books.size(), getWidth(), getHeight(), density);
        scroller.setCount(books.size());
        scroller.setFocus(selected);
        lastTick = -1;
        closePull = 0f;
        tracking = false;
        updateContentDescription();
        invalidate();
    }

    void onShown() {
        lastFrameNanos = 0L;
        tracking = false;
        closePull = 0f;
        scroller.cancelDrag();
        updateContentDescription();
        invalidate();
    }

    /** Screen rectangle of one book's projected solid; used for hit testing and the fly-out. */
    android.graphics.RectF spineBounds(long bookId) {
        if (books.isEmpty() || getWidth() <= 0) return null;
        int index = indexOf(bookId);
        if (index < 0) return null;
        model.configure(books.size(), getWidth(), getHeight(), density);
        model.move(scroller.position());
        RectF out = new RectF();
        if (!renderer.bounds(model, books, 0f, 0f, density, index, out)) return null;
        out.offset(0f, verticalOffset());
        return out;
    }

    private int indexOf(long bookId) {
        for (int i = 0; i < books.size(); i++) if (books.get(i).id == bookId) return i;
        return -1;
    }

    private float verticalOffset() {
        return (getHeight() - model.rowHeight()) * .5f;
    }

    // ------------------------------------------------------------------ drawing

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        model.configure(books.size(), w, h, density);
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (books.isEmpty()) { drawEmpty(c, w, h); return; }
        model.configure(books.size(), w, h, density);
        model.move(scroller.position());
        c.save();
        c.translate(0f, verticalOffset() + closePull);
        renderer.draw(c, model, books, 0f, 0f, density, coverSource);
        c.restore();
        drawLabel(c);
    }

    private void drawEmpty(Canvas c, int w, int h) {
        labelPaint.setTypeface(sans);
        labelPaint.setTextSize(dp(14));
        labelPaint.setColor(colors.muted);
        c.drawText(EMPTY_HINT, w * .5f, h * .5f, labelPaint);
    }

    /** One quiet line under the centred book: 《title》· author. */
    private void drawLabel(Canvas c) {
        int focus = scroller.focus();
        if (focus < 0 || focus >= books.size()) return;
        float[] unused = null;
        RectF bounds = new RectF();
        if (!renderer.bounds(model, books, 0f, 0f, density, focus, bounds)) return;
        float baseline = bounds.bottom + verticalOffset() + dp(18f) + closePull;
        if (baseline > getHeight() - dp(6f)) baseline = getHeight() - dp(6f);
        Book book = books.get(focus);
        scratchText.setLength(0);
        scratchText.append('《').append(safe(book.title)).append('》').append(" · ").append(safe(book.author));
        String text = scratchText.toString();
        labelPaint.setTypeface(sans);
        labelPaint.setTextSize(dp(LABEL_SIZE_DP));
        labelPaint.setColor(colors.muted);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        float maxWidth = getWidth() - dp(24f);
        if (labelPaint.measureText(text) > maxWidth) {
            int count = Math.max(1, labelPaint.breakText(text, true, Math.max(dp(10f), maxWidth - dp(10f)), null));
            float used = labelPaint.measureText(text, 0, count);
            float ellipsis = labelPaint.measureText(ELLIPSIS);
            float start = getWidth() * .5f - (used + ellipsis) * .5f;
            labelPaint.setTextAlign(Paint.Align.LEFT);
            c.drawText(text, 0, count, start, baseline, labelPaint);
            c.drawText(ELLIPSIS, start + used, baseline, labelPaint);
            labelPaint.setTextAlign(Paint.Align.CENTER);
        } else {
            c.drawText(text, getWidth() * .5f, baseline, labelPaint);
        }
    }

    /** Lazily renders one cover with the project's own artwork generator. */
    private Bitmap coverFor(Book book, int pixelWidth) {
        Bitmap cached = covers.get(book.id);
        if (cached != null && !cached.isRecycled()) return cached;
        int width = Math.max(64, Math.min(COVER_PX, pixelWidth > 0 ? pixelWidth : COVER_PX));
        int height = Math.max(64, Math.round(width * 1.4667f));
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        new CoverArt().draw(new Canvas(bitmap), width, height, safe(book.title), safe(book.author));
        covers.put(book.id, bitmap);
        return bitmap;
    }

    // ------------------------------------------------------------------ gestures

    @android.annotation.SuppressLint("ClickableViewAccessibility") // Taps are mirrored by performClick and accessibility actions.
    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (books.isEmpty()) return true;
            model.configure(books.size(), getWidth(), getHeight(), density);
            wasSettled = !scroller.isAnimating() && atStop();
            stopFrames();
            tracking = true;
            activePointer = event.getPointerId(0);
            downX = event.getX();
            downY = event.getY();
            closePull = 0f;
            gesture.begin(downX, downY);
            scroller.beginDrag(downX);
            trackVelocity(event);
            return true;
        }
        if (!tracking) return true;
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_CANCEL) {
            absorb();
            return true;
        }
        int index = event.findPointerIndex(activePointer);
        if (index < 0) { absorb(); return true; }
        trackVelocity(event);
        float x = event.getX(index), y = event.getY(index);
        if (action == MotionEvent.ACTION_MOVE) {
            ShelfGesture.State state = gesture.move(x, y);
            if (state == ShelfGesture.State.HORIZONTAL) {
                scroller.drag(x, model.pitch(), density);
                tickSelection(true);
            } else if (state == ShelfGesture.State.VERTICAL_CLOSE) {
                closePull = Math.min(dp(24f), Math.max(0f, gesture.dy() * .35f));
            }
            invalidate();
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            gesture.move(x, y);
            tracking = false;
            float velocityX = releaseVelocity();
            ShelfGesture.State state = gesture.state();
            boolean close = gesture.shouldClose();
            boolean tap = gesture.isTap();
            gesture.cancel();
            closePull = 0f;
            if (close) {
                scroller.cancelDrag();
                invalidate();
                listener.onClose();
                return true;
            }
            if (tap) {
                tapAt(downX, downY);
            } else if (state == ShelfGesture.State.HORIZONTAL) {
                scroller.endDrag(velocityX, model.pitch(), density);
            } else {
                scroller.cancelDrag();
            }
            pump();
            invalidate();
            return true;
        }
        return true;
    }

    private void absorb() {
        tracking = false;
        gesture.cancel();
        closePull = 0f;
        scroller.cancelDrag();
        pump();
        invalidate();
    }

    /** A settled, centred book opens; any other tap only centres that book. */
    private void tapAt(float x, float y) {
        int hit = bookAt(x, y);
        int centred = scroller.focus();
        if (hit < 0) { scroller.cancelDrag(); return; }
        if (ShelfTapPolicy.shouldOpen(hit, centred, wasSettled)) {
            scroller.setFocus(hit);
            listener.onOpen(books.get(hit).id);
            return;
        }
        scroller.settleTo(hit);
    }

    /** Front-most silhouette wins: the centred book, then neighbours outwards. */
    private int bookAt(float x, float y) {
        if (books.isEmpty() || getWidth() <= 0) return -1;
        int focus = scroller.focus();
        RectF bounds = new RectF();
        if (renderer.bounds(model, books, 0f, 0f, density, focus, bounds)) {
            bounds.offset(0f, verticalOffset());
            if (bounds.contains(x, y)) return focus;
        }
        int max = Math.max(focus, books.size() - 1 - focus);
        for (int step = 1; step <= max; step++) {
            for (int i : new int[]{focus - step, focus + step}) {
                if (i < 0 || i >= books.size()) continue;
                if (!renderer.bounds(model, books, 0f, 0f, density, i, bounds)) continue;
                bounds.offset(0f, verticalOffset());
                if (bounds.contains(x, y)) return i;
            }
        }
        return -1;
    }

    private boolean atStop() {
        int focus = scroller.focus();
        return focus >= 0 && focus < books.size() && Math.abs(scroller.position() - focus) < .01f;
    }

    /** Gear ratchet: tick whenever the row crosses a book, and again when it lands. */
    private void tickSelection(boolean moving) {
        int focus = scroller.focus();
        if (focus != lastTick) {
            if (lastTick >= 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            lastTick = focus;
        } else if (!moving) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        }
    }

    private void trackVelocity(MotionEvent event) {
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(event);
    }

    private float releaseVelocity() {
        if (velocity == null) return 0f;
        velocity.computeCurrentVelocity(1000);
        float vx = velocity.getXVelocity(activePointer);
        velocity.recycle();
        velocity = null;
        if (Float.isNaN(vx) || Float.isInfinite(vx)) return 0f;
        return Math.max(-8000f, Math.min(8000f, vx));
    }

    // ------------------------------------------------------------------ frames

    private void pump() {
        if (lastFrameNanos == 0L && scroller.isAnimating()) {
            lastFrameNanos = System.nanoTime();
            postOnAnimation(frame);
        }
    }

    private void stopFrames() {
        lastFrameNanos = 0L;
        removeCallbacks(frame);
    }

    // ------------------------------------------------------------------ accessibility

    @Override public boolean performClick() {
        super.performClick();
        int focus = scroller.focus();
        if (focus >= 0 && focus < books.size()) listener.onOpen(books.get(focus).id);
        return true;
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClassName("android.widget.HorizontalScrollView");
        info.setScrollable(books.size() > 1);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
        if (scroller.focus() > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        if (scroller.focus() < books.size() - 1) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
    }

    @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return step(1);
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return step(-1);
        return super.performAccessibilityAction(action, arguments);
    }

    private boolean step(int delta) {
        int target = scroller.focus() + delta;
        if (target < 0 || target >= books.size()) return false;
        scroller.settleTo(target);
        pump();
        invalidate();
        updateContentDescription();
        return true;
    }

    @Override protected void onDetachedFromWindow() {
        stopFrames();
        if (velocity != null) { velocity.recycle(); velocity = null; }
        super.onDetachedFromWindow();
    }

    private void updateContentDescription() {
        scratchText.setLength(0);
        scratchText.append("书架，共 ").append(books.size()).append(" 本");
        int focus = scroller.focus();
        if (focus >= 0 && focus < books.size()) {
            scratchText.append("，当前《").append(safe(books.get(focus).title)).append('》');
        }
        setContentDescription(scratchText.toString());
    }

    private static String safe(String value) { return value == null ? "" : value; }
}
