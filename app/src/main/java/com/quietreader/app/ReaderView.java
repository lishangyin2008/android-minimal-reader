package com.quietreader.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Paginated plain-text page view. Draws one page at a time; page boundaries are computed lazily on a
 * background thread from the real view size, and the reading position is kept as a character offset.
 * No persistent chrome: the page indicator stays hidden until the middle of the page is tapped.
 */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic view requires palette and listener.
final class ReaderView extends View implements PaginationTask.Callback {
    interface Listener { void onPositionChanged(int offset, float fraction); }

    /** One daemon worker for all instances: size changes queue up instead of spawning threads. */
    private static final ExecutorService PAGINATOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "paginate");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });

    private final Palette colors;
    private final Listener listener;
    private final TextPaint body = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chrome = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final AtomicInteger generation = new AtomicInteger();
    private final float density, scaledDensity, touchSlop;

    private String title = "", text = "";
    private int anchor;               // logical position: offset of the first character of the current page
    private int[] pageStarts = new int[0];
    private int pageCount, page;
    private boolean complete;
    private PageLayout pageLayout;    // main-thread layout used for drawing
    private float padX, contentTop, contentWidth, contentHeight, footerBaseline;
    private float downX, downY;
    private boolean tracking;
    private boolean chromeVisible;    // page indicator is hidden by default; middle tap toggles it

    ReaderView(Context context, Palette colors, Listener listener) {
        super(context); this.colors = colors; this.listener = listener;
        density = getResources().getDisplayMetrics().density;
        scaledDensity = getResources().getDisplayMetrics().scaledDensity;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        body.setColor(colors.ink); body.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        chrome.setColor(colors.muted); chrome.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        chrome.setTextSize(11 * scaledDensity); chrome.setLetterSpacing(.08f);
        setClickable(true); setFocusable(true);
    }

    void setBook(String title, String text, int offset) {
        this.title = title; this.text = text;
        anchor = Math.max(0, Math.min(offset, Math.max(0, text.length() - 1)));
        paginate();
    }

    int getOffset() { return anchor; }

    float getFraction() { return text.isEmpty() ? 0 : Math.min(1f, (float) anchor / text.length()); }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) { paginate(); }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (pageCount == 0) paginate();
    }

    @Override protected void onDetachedFromWindow() {
        generation.incrementAndGet(); // drop any in-flight pagination
        pageCount = 0; complete = false;
        super.onDetachedFromWindow();
    }

    /** (Re)computes the page geometry and restarts background pagination for the current size and text. */
    private void paginate() {
        int mine = generation.incrementAndGet();
        pageCount = 0; complete = false; pageStarts = new int[0]; page = 0;
        pageLayout = null;
        int w = getWidth(), h = getHeight();
        if (text.isEmpty() || w <= 0 || h <= 0) { invalidate(); return; }
        padX = 28 * density;
        contentTop = 32 * density;
        footerBaseline = h - 16 * density;
        contentWidth = Math.max(40 * density, w - 2 * padX);
        contentHeight = Math.max(60 * density, h - contentTop - 30 * density);
        body.setTextSize(18 * scaledDensity);
        Paint.FontMetrics fm = body.getFontMetrics();
        float lineHeight = (fm.descent - fm.ascent) + 6 * density;
        float baseline = -fm.ascent + 3 * density;
        float gap = 7 * density;
        pageLayout = new PageLayout(body, contentWidth, contentHeight, lineHeight, gap, baseline);
        // The worker owns a private Paint: Paint is not safe to measure from two threads at once.
        PageLayout worker = new PageLayout(new TextPaint(body), contentWidth, contentHeight, lineHeight, gap, baseline);
        PAGINATOR.execute(new PaginationTask(text, worker, anchor, generation, mine, this));
        invalidate();
    }

    @Override public void onPages(int[] starts, int count, boolean complete) {
        pageStarts = starts; pageCount = count; this.complete = complete;
        page = pageContaining(anchor);
        showPage();
    }

    /** Index of the last page whose start is at or before {@code offset}. */
    private int pageContaining(int offset) {
        int lo = 0, hi = pageCount - 1;
        while (lo < hi) {
            int mid = (lo + hi + 1) >>> 1;
            if (pageStarts[mid] <= offset) lo = mid; else hi = mid - 1;
        }
        return Math.max(0, lo);
    }

    private void showPage() {
        if (pageLayout == null || pageCount == 0) return;
        pageLayout.layout(text, pageStarts[page]);
        int end = pageLayout.count > 0 ? pageLayout.ends[pageLayout.count - 1] : pageStarts[page];
        setContentDescription(text.substring(pageStarts[page], Math.max(pageStarts[page], end)));
        invalidate();
    }

    boolean goTo(int target) {
        if (target < 0 || target >= pageCount || target == page) return false;
        page = target; anchor = pageStarts[page];
        showPage();
        listener.onPositionChanged(anchor, getFraction());
        return true;
    }

    @Override protected void onDraw(Canvas c) {
        c.drawColor(colors.paper);
        chrome.setTextAlign(Paint.Align.CENTER);
        if (pageLayout == null || pageCount == 0) {
            c.drawText("正在排版…", getWidth() / 2f, footerBaseline, chrome);
            return;
        }
        for (int i = 0; i < pageLayout.count; i++) {
            c.drawText(text, pageLayout.starts[i], pageLayout.ends[i], padX, contentTop + pageLayout.baselines[i], body);
        }
        if (chromeVisible) {
            String indicator = (page + 1) + (complete ? " / " + pageCount : "")
                    + "  ·  " + Math.round(getFraction() * 100) + "%";
            c.drawText(indicator, getWidth() / 2f, footerBaseline, chrome);
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // Taps and swipes are mirrored by accessibility scroll actions.
    @Override public boolean onTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getX(); downY = event.getY(); tracking = true; return true;
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_POINTER_DOWN:
                tracking = false; return true;
            case MotionEvent.ACTION_UP:
                if (!tracking) return true;
                tracking = false;
                float dx = event.getX() - downX, dy = event.getY() - downY;
                if (Math.abs(dx) > touchSlop * 3 && Math.abs(dx) > Math.abs(dy) * 1.3f) {
                    goTo(page + (dx < 0 ? 1 : -1));
                } else if (Math.max(Math.abs(dx), Math.abs(dy)) <= touchSlop) {
                    float x = event.getX() / Math.max(1, getWidth());
                    if (x < .35f) { chromeVisible = false; goTo(page - 1); }
                    else if (x > .65f) { chromeVisible = false; goTo(page + 1); }
                    else { chromeVisible = !chromeVisible; invalidate(); }
                    performClick();
                }
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return goTo(page + 1);
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return goTo(page - 1);
        return super.performAccessibilityAction(action, arguments);
    }
}
