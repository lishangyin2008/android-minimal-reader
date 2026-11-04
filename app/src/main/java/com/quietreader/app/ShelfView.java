package com.quietreader.app;

import android.content.Context;
import android.animation.ValueAnimator;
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
import android.view.animation.DecelerateInterpolator;
import android.widget.OverScroller;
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
    interface Listener {
        void onOpen(long bookId);
        void onClose();
        /** The centred book changed (drag, tap or accessibility step). */
        void onFocus(long bookId);
    }

    /** Cover bitmaps are generated once per book and cached; sized for the pulled-forward cover. */
    private static final int COVER_PX = 512;
    private static final float LABEL_SIZE_DP = 10f;
    private static final String ELLIPSIS = "…";
    private String emptyHint = "书架还是空的 · 点 + 导入";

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
    private final ShelfGridModel grid = new ShelfGridModel();
    private final OverScroller gridScroller;
    private final Paint surfacePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private boolean flat, headerTracking, gridDragging, gridCanClose;
    private float gridScroll, gridStartScroll, modeProgress;
    private int headerTarget;
    private ValueAnimator modeAnimator;
    private static final int ACTION_MODE = 0x01020001;
    private static final String DISPLAY_PREFS = "shelf_display";
    private static final String KEY_FLAT = "flat";
    /** Space the host keeps for its own chrome: books are centred between these two edges. */
    private int insetTop, insetBottom;
    private String groupTitle = "";
    /** The orbit host owns stationary chrome; cabins draw only books and empty-state text. */
    private boolean cabinPresentation;
    void setCabinPresentation(boolean value) { cabinPresentation = value; invalidate(); }

    /**
     * Orbit displacement of this cabin. The view itself stays screen-sized and fixed, so no view or
     * layer boundary can cut a book that is merely moving; the content is translated inside it.
     */
    private float cabinTx, cabinTy;
    private final float[] cabinVisible = new float[4];
    private final float[] gridBand = new float[4];

    void setCabinOffset(float tx, float ty) {
        float nx = Float.isNaN(tx) || Float.isInfinite(tx) ? 0f : tx;
        float ny = Float.isNaN(ty) || Float.isInfinite(ty) ? 0f : ty;
        if (nx == cabinTx && ny == cabinTy) return;
        cabinTx = nx;
        cabinTy = ny;
        invalidate();
    }

    /**
     * Cabins are stacked full-screen views, so only the settled, enabled one may take touches. A
     * cabin that is disabled or displaced reports no hit and lets the touch fall through.
     */
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (cabinPresentation && (!isEnabled() || cabinTx != 0f || cabinTy != 0f)) return false;
        return super.dispatchTouchEvent(event);
    }
    void setSelectionLift(float value) { model.setSelectionLift(value); invalidate(); }
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    /**
     * Several shelves can be alive at once (one per group); the 立体/平面 choice lives in
     * SharedPreferences, so every shelf follows a toggle made on any of them. Held in a field
     * because SharedPreferences keeps its listeners weakly.
     */
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener displayListener =
            (prefs, key) -> {
                if (KEY_FLAT.equals(key)) applyFlat(prefs.getBoolean(KEY_FLAT, false), false);
            };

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
        this.gridScroller = new OverScroller(context);
        flat = context.getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE).getBoolean(KEY_FLAT, false);
        modeProgress = flat ? 1f : 0f;
        titlePaint.setTypeface(Typeface.create("sans-serif", Typeface.BOLD));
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
        stopFrames();
        gridScroller.forceFinished(true);
        books.clear();
        if (source != null) books.addAll(source);
        int selected = 0;
        for (int i = 0; i < books.size(); i++) {
            if (books.get(i).id == selectedId) { selected = i; break; }
        }
        // Drop cached covers for books that left the shelf (API 23: no Collection.removeIf).
        {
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
        model.configure(books.size(), getWidth(), modelHeight(), density);
        configureGrid();
        scroller.setCount(books.size());
        scroller.setFocus(selected);
        lastTick = -1;
        closePull = 0f;
        tracking = false;
        updateContentDescription();
        invalidate();
    }

    void onShown() {
        gridScroller.forceFinished(true);
        lastFrameNanos = 0L;
        tracking = false;
        closePull = 0f;
        scroller.cancelDrag();
        if (flat) revealFocusedCover();
        else pump();
        updateContentDescription();
        invalidate();
    }

    /** Screen rectangle of one book's projected solid; used for hit testing and the fly-out. */
    android.graphics.RectF spineBounds(long bookId) {
        if (books.isEmpty() || getWidth() <= 0) return null;
        int index = indexOf(bookId);
        if (index < 0) return null;
        if (flat) {
            configureGrid();
            return new RectF(grid.x(index), grid.y(index, gridScroll),
                    grid.x(index) + grid.coverWidth, grid.y(index, gridScroll) + grid.coverHeight);
        }
        model.configure(books.size(), getWidth(), modelHeight(), density);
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

    /** Height the books may use: the view minus the host's top and bottom chrome. */
    private int modelHeight() {
        return Math.max(1, getHeight() - insetTop - insetBottom);
    }

    private float verticalOffset() {
        return insetTop + (modelHeight() - model.rowHeight()) * .5f;
    }

    /** Reserves room (in px) for the header strip above and the info panel below the books. */
    void setContentInsets(int topPx, int bottomPx) {
        int top = Math.max(0, topPx), bottom = Math.max(0, bottomPx);
        if (top == insetTop && bottom == insetBottom) return;
        insetTop = top;
        insetBottom = bottom;
        model.configure(books.size(), getWidth(), modelHeight(), density);
        gridScroller.forceFinished(true);
        configureGrid();
        invalidate();
    }

    /** Large faint group name drawn behind the books. */
    void setGroupTitle(String title) {
        String next = title == null ? "" : title;
        if (next.equals(groupTitle)) return;
        groupTitle = next;
        invalidate();
    }

    /**
     * Centres a book without telling the listener (the host already knows). No-op for unknown ids
     * and when the book is already centred, so repeated calls never restart the animation.
     */
    void focusBook(long bookId) {
        int index = indexOf(bookId);
        if (index < 0 || index == scroller.focus()) return;
        stopFrames();
        scroller.setFocus(index);
        lastTick = index;
        if (flat) revealFocusedCover();
        updateContentDescription();
        invalidate();
    }

    private float gridBottom() {
        return getHeight() - insetBottom;
    }

    // ------------------------------------------------------------------ drawing

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        model.configure(books.size(), w, modelHeight(), density);
        gridScroller.forceFinished(true);
        configureGrid();
    }

    /** Group name, low contrast, under the host's header strip and behind every book. */
    private void drawGroupTitle(Canvas c) {
        if (groupTitle.isEmpty()) return;
        float size = dp(56);
        titlePaint.setTextSize(size);
        titlePaint.setColor(colors.muted);
        titlePaint.setAlpha(colors.dark ? 46 : 52);
        float maxWidth = getWidth() - dp(48);
        String text = groupTitle;
        while (text.length() > 1 && titlePaint.measureText(text) > maxWidth) {
            text = text.substring(0, text.length() - 1);
        }
        if (text.length() < groupTitle.length()) text = text.substring(0, Math.max(1, text.length() - 1)) + ELLIPSIS;
        float baseline = Math.max(dp(76), insetTop) + size * .95f;
        c.drawText(text, dp(22), baseline, titlePaint);
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (!cabinPresentation) drawGroupTitle(c);
        if (books.isEmpty()) {
            int saved = c.save();
            translateIntoCabin(c, w, h);
            drawEmpty(c, w, h);
            c.restoreToCount(saved);
            if (!cabinPresentation) drawHeader(c);
            return;
        }
        // Layers are opened at the fixed screen bounds, before the cabin offset, so a displaced
        // cabin is never cropped to its own (moved) rectangle.
        if (modeProgress < 1f) {
            int layer = c.saveLayerAlpha(0, 0, w, h, Math.round(255 * (1f - modeProgress)));
            translateIntoCabin(c, w, h);
            c.translate(0, -dp(12) * modeProgress);
            drawArchive(c);
            c.restoreToCount(layer);
        }
        if (modeProgress > 0f) {
            int layer = c.saveLayerAlpha(0, 0, w, h, Math.round(255 * modeProgress));
            translateIntoCabin(c, w, h);
            c.translate(0, dp(16) * (1f - modeProgress));
            drawGrid(c);
            c.restoreToCount(layer);
        }
        if (!cabinPresentation) drawHeader(c);
    }

    /**
     * Moves the canvas by the orbit offset and keeps the visible part of the screen as the clip, so
     * the renderer's culling (which reads the clip bounds) sees exactly what is on screen.
     */
    private void translateIntoCabin(Canvas c, int w, int h) {
        if (cabinTx == 0f && cabinTy == 0f) return;
        if (!ShelfOrbit.visibleLocalRect(cabinTx, cabinTy, w, h, insetTop, cabinVisible)) {
            c.clipRect(0, 0, 0, 0);
            return;
        }
        c.translate(cabinTx, cabinTy);
        c.clipRect(cabinVisible[0], cabinVisible[1], cabinVisible[2], cabinVisible[3]);
    }

    private void drawArchive(Canvas c) {
        int w = getWidth();
        model.configure(books.size(), w, modelHeight(), density);
        model.move(scroller.position());
        c.save();
        c.translate(0f, verticalOffset() + closePull);
        renderer.draw(c, model, books, 0f, 0f, density, coverSource);
        c.restore();
        // Title and author now live in the fixed bottom-left panel (Compose), not under the book.
    }

    private void configureGrid() {
        grid.configure(books.size(), getWidth(), Math.max(1, getHeight()), density, insetTop, insetBottom);
        gridScroll = grid.clamp(gridScroll);
    }

    /** Lower edge of the host's header: nothing of the flat grid is drawn or hit above it. */
    private float headerBottom() {
        return Math.max(dp(76), insetTop);
    }

    private void revealFocusedCover() {
        configureGrid();
        int focus = scroller.focus();
        if (focus < 0 || focus >= books.size()) return;
        float y = grid.y(focus, gridScroll);
        if (y < grid.top) gridScroll -= grid.top - y;
        else if (y + grid.coverHeight > gridBottom())
            gridScroll += y + grid.coverHeight - gridBottom() + dp(40);
        gridScroll = grid.clamp(gridScroll);
    }

    private void drawGrid(Canvas c) {
        configureGrid();
        int saved = c.save();
        // Fixed screen band expressed in cabin-local pixels: neither the clip nor the row
        // enumeration moves with a displaced cabin, so exposed rows render.
        ShelfOrbit.gridClip(cabinTx, cabinTy, getWidth(), headerBottom(), gridBottom(), gridBand);
        c.clipRect(gridBand[0], gridBand[1], gridBand[2], gridBand[3]);
        c.translate(0, closePull);
        for (int i = 0; i < books.size(); i++) {
            float y = grid.y(i, gridScroll);
            if (!ShelfOrbit.rowVisible(y, grid.rowHeight, gridBand[1], gridBand[3])) continue;
            Book book = books.get(i);
            scratch.set(grid.x(i), y, grid.x(i) + grid.coverWidth, y + grid.coverHeight);
            surfacePaint.setColor(colors.dark ? 0x35000000 : 0x16374760);
            c.drawRoundRect(scratch.left + dp(3), scratch.top + dp(5), scratch.right + dp(3),
                    scratch.bottom + dp(5), dp(3), dp(3), surfacePaint);
            surfacePaint.setAlpha(255);
            c.drawBitmap(coverFor(book, COVER_PX), null, scratch, surfacePaint);
            labelPaint.setTextAlign(Paint.Align.LEFT);
            labelPaint.setTextSize(dp(12));
            labelPaint.setColor(colors.ink);
            c.drawText(fit(safe(book.title), grid.coverWidth), scratch.left, scratch.bottom + dp(20), labelPaint);
            labelPaint.setTextSize(dp(10));
            labelPaint.setColor(colors.muted);
            c.drawText(fit(safe(book.author), grid.coverWidth), scratch.left, scratch.bottom + dp(37), labelPaint);
        }
        labelPaint.setTextAlign(Paint.Align.CENTER);
        c.restoreToCount(saved);
    }

    private String fit(String value, float width) {
        if (labelPaint.measureText(value) <= width) return value;
        int end = labelPaint.breakText(value, true, Math.max(0, width - labelPaint.measureText(ELLIPSIS)), null);
        if (end > 0 && end < value.length() && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end) + ELLIPSIS;
    }

    private void drawHeader(Canvas c) {
        surfacePaint.setColor(colors.background);
        c.drawRect(0, 0, getWidth(), dp(76), surfacePaint);
        float right = getWidth() - dp(22), left = right - dp(144);
        surfacePaint.setColor(colors.paper);
        c.drawRoundRect(left, dp(20), right, dp(64), dp(22), dp(22), surfacePaint);
        float selected = left + dp(3) + modeProgress * dp(72);
        surfacePaint.setColor(colors.selected);
        c.drawRoundRect(selected, dp(23), selected + dp(66), dp(61), dp(19), dp(19), surfacePaint);
        labelPaint.setTypeface(sans);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTextSize(dp(12));
        labelPaint.setColor(colors.ink);
        c.drawText("立体", left + dp(36), dp(47), labelPaint);
        c.drawText("平面", left + dp(108), dp(47), labelPaint);
        labelPaint.setTextAlign(Paint.Align.LEFT);
        labelPaint.setTextSize(dp(18));
        if (left > dp(100)) c.drawText("书架", dp(24), dp(47), labelPaint);
        labelPaint.setTextAlign(Paint.Align.CENTER);
    }

    /** A tap on the 立体/平面 switch of this shelf. */
    private void setFlat(boolean value) {
        applyFlat(value, true);
    }

    /**
     * Switches mode. {@code byUser} is true for the shelf that was touched: it writes the shared
     * preference (which tells every other shelf), vibrates and announces. Followers only animate.
     */
    private void applyFlat(boolean value, boolean byUser) {
        if (flat == value) return;
        stopFrames();
        gridScroller.forceFinished(true);
        gesture.cancel();
        tracking = false;
        closePull = 0;
        scroller.cancelDrag();
        if (velocity != null) { velocity.recycle(); velocity = null; }
        flat = value;
        if (flat) revealFocusedCover();
        else pump();
        if (modeAnimator != null) modeAnimator.cancel();
        float scale = android.provider.Settings.Global.getFloat(getContext().getContentResolver(),
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        if (scale == 0f) { modeProgress = flat ? 1f : 0f; invalidate(); }
        else {
            modeAnimator = ValueAnimator.ofFloat(modeProgress, flat ? 1f : 0f);
            modeAnimator.setDuration(280);
            modeAnimator.setInterpolator(new DecelerateInterpolator(1.5f));
            modeAnimator.addUpdateListener(animation -> { modeProgress = (float) animation.getAnimatedValue(); invalidate(); });
            modeAnimator.start();
        }
        updateContentDescription();
        if (byUser) {
            performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
            announceForAccessibility(flat ? "已切换平面书架" : "已切换立体书架");
            // Last: this notifies the other shelves, which call applyFlat(value, false) inline.
            getContext().getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_FLAT, flat).apply();
        }
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        android.content.SharedPreferences prefs = getContext().getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE);
        prefs.registerOnSharedPreferenceChangeListener(displayListener);
        // A shelf created or re-attached after a toggle elsewhere catches up without animating.
        boolean stored = prefs.getBoolean(KEY_FLAT, false);
        if (stored != flat) {
            flat = stored;
            modeProgress = flat ? 1f : 0f;
            if (flat) revealFocusedCover();
            updateContentDescription();
            invalidate();
        }
    }

    @Override public void computeScroll() {
        if (gridScroller.computeScrollOffset()) {
            gridScroll = grid.clamp(gridScroller.getCurrY());
            postInvalidateOnAnimation();
        }
    }

    private void drawEmpty(Canvas c, int w, int h) {
        labelPaint.setTypeface(sans);
        labelPaint.setTextSize(dp(14));
        labelPaint.setColor(colors.muted);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        c.drawText(emptyHint, w * .5f, insetTop + modelHeight() * .5f + dp(6), labelPaint);
    }

    /** Text shown when the visible group has no books; the Compose chrome adds the group name. */
    void setEmptyHint(String hint) {
        emptyHint = hint == null ? "" : hint;
        invalidate();
    }

    /** Id of the centred book, or -1 on an empty shelf. */
    long focusedBookId() {
        int focus = scroller.focus();
        return focus >= 0 && focus < books.size() ? books.get(focus).id : -1L;
    }

    /** One quiet line under the centred book: 《title》· author. */
    private void drawLabel(Canvas c) {
        int focus = scroller.focus();
        if (focus < 0 || focus >= books.size()) return;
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

    @Override public void setEnabled(boolean enabled) {
        if (!enabled && isEnabled() && scroller != null && gesture != null) {
            // A dial gesture can interrupt an ongoing book drag or fling. Freeze at its nearest
            // book before swallowing ACTION_UP, so no half-open drag survives the orbit.
            tracking = false;
            headerTracking = false;
            closePull = 0f;
            gesture.cancel();
            gridScroller.forceFinished(true);
            if (velocity != null) { velocity.recycle(); velocity = null; }
            stopFrames();
            scroller.setFocus(scroller.focus());
            invalidate();
        }
        super.setEnabled(enabled);
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // Taps are mirrored by performClick and accessibility actions.
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return true;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            float left = getWidth() - dp(166);
            headerTracking = !cabinPresentation && event.getY() >= dp(20) && event.getY() <= dp(64)
                    && event.getX() >= left && event.getX() <= getWidth() - dp(22);
            if (headerTracking) {
                downX = event.getX(); downY = event.getY();
                headerTarget = event.getX() < left + dp(72) ? 0 : 1;
                return true;
            }
        }
        if (headerTracking) {
            if (action == MotionEvent.ACTION_UP) {
                headerTracking = false;
                if (Math.abs(event.getX() - downX) < touchSlop && Math.abs(event.getY() - downY) < touchSlop)
                    setFlat(headerTarget == 1);
            } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) headerTracking = false;
            return true;
        }
        if (modeAnimator != null && modeAnimator.isRunning()) return true;
        if (flat) return onGridTouch(event);
        if (action == MotionEvent.ACTION_DOWN) {
            if (books.isEmpty()) return true;
            model.configure(books.size(), getWidth(), modelHeight(), density);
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

    private boolean onGridTouch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            configureGrid();
            boolean moving = !gridScroller.isFinished();
            gridScroller.forceFinished(true);
            activePointer = event.getPointerId(0);
            downX = event.getX(); downY = event.getY();
            gridStartScroll = gridScroll;
            gridCanClose = gridScroll <= .5f && !moving;
            gridDragging = moving;
            tracking = true;
            closePull = 0;
            if (velocity != null) velocity.recycle();
            velocity = VelocityTracker.obtain();
            trackVelocity(event);
            return true;
        }
        if (!tracking) return true;
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_CANCEL) {
            tracking = false; closePull = 0;
            if (velocity != null) { velocity.recycle(); velocity = null; }
            invalidate(); return true;
        }
        int index = event.findPointerIndex(activePointer);
        if (index < 0) {
            tracking = false; closePull = 0;
            if (velocity != null) { velocity.recycle(); velocity = null; }
            invalidate(); return true;
        }
        trackVelocity(event);
        float x = event.getX(index), y = event.getY(index);
        float dx = x - downX, dy = y - downY;
        if (Math.max(Math.abs(dx), Math.abs(dy)) > touchSlop) gridDragging = true;
        if (action == MotionEvent.ACTION_MOVE) {
            gridScroll = grid.clamp(gridStartScroll - dy);
            closePull = gridCanClose && dy > touchSlop && dy > Math.abs(dx) * 1.25f
                    ? Math.min(dp(28), dy * .3f) : 0;
            invalidate(); return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            tracking = false;
            if (gridCanClose && gridDragging && dy >= dp(80) && dy > Math.abs(dx) * 1.25f) {
                closePull = 0;
                if (velocity != null) { velocity.recycle(); velocity = null; }
                listener.onClose(); return true;
            }
            closePull = 0;
            if (!gridDragging) {
                int hit = grid.hit(x, y, gridScroll, books.size());
                if (hit >= 0 && y >= headerBottom() && y <= gridBottom()) {
                    scroller.setFocus(hit);
                    if (velocity != null) { velocity.recycle(); velocity = null; }
                    listener.onOpen(books.get(hit).id); return true;
                }
            } else if (velocity != null) {
                velocity.computeCurrentVelocity(1000);
                float vy = velocity.getYVelocity(activePointer);
                if (!Float.isNaN(vy) && !Float.isInfinite(vy)) {
                    gridScroller.fling(0, Math.round(gridScroll), 0,
                            Math.round(Math.max(-8000f, Math.min(8000f, -vy))), 0, 0, 0, Math.round(grid.maxScroll));
                    postInvalidateOnAnimation();
                }
            }
            if (velocity != null) { velocity.recycle(); velocity = null; }
            invalidate(); return true;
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
            if (focus >= 0 && focus < books.size()) listener.onFocus(books.get(focus).id);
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
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(ACTION_MODE, flat ? "切换立体书架" : "切换平面书架"));
        if (scroller.focus() > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
        if (scroller.focus() < books.size() - 1) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
    }

    @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
        if (action == ACTION_MODE) { setFlat(!flat); return true; }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return step(1);
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return step(-1);
        return super.performAccessibilityAction(action, arguments);
    }

    private boolean step(int delta) {
        int target = scroller.focus() + delta;
        if (target < 0 || target >= books.size()) return false;
        scroller.settleTo(target);
        if (flat) {
            configureGrid();
            float y = grid.y(target, gridScroll);
            float destination = gridScroll;
            if (y < grid.top) destination -= grid.top - y;
            else if (y + grid.coverHeight > gridBottom()) destination += y + grid.coverHeight - gridBottom() + dp(40);
            gridScroller.startScroll(0, Math.round(gridScroll), 0, Math.round(grid.clamp(destination) - gridScroll), 240);
            postInvalidateOnAnimation();
        }
        pump();
        invalidate();
        updateContentDescription();
        return true;
    }

    @Override protected void onDetachedFromWindow() {
        getContext().getSharedPreferences(DISPLAY_PREFS, Context.MODE_PRIVATE)
                .unregisterOnSharedPreferenceChangeListener(displayListener);
        stopFrames();
        gridScroller.forceFinished(true);
        if (modeAnimator != null) { modeAnimator.cancel(); modeProgress = flat ? 1f : 0f; }
        if (velocity != null) { velocity.recycle(); velocity = null; }
        super.onDetachedFromWindow();
    }

    private void updateContentDescription() {
        scratchText.setLength(0);
        scratchText.append("书架，共 ").append(books.size()).append(" 本");
        scratchText.append(flat ? "，平面模式，上下滑动浏览，到顶下拉收起" : "，立体模式，左右滑动选书，下滑收起");
        int focus = scroller.focus();
        if (focus >= 0 && focus < books.size()) {
            scratchText.append("，当前《").append(safe(books.get(focus).title)).append('》');
        }
        setContentDescription(scratchText.toString());
    }

    private static String safe(String value) { return value == null ? "" : value; }
}
