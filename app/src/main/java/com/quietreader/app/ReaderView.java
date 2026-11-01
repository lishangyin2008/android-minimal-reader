package com.quietreader.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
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
    private float padX, contentTop, contentLeft, contentWidth, contentHeight, footerBaseline;
    private float downX, downY;
    private boolean tracking;
    private boolean chromeVisible;    // page indicator is hidden by default; middle tap toggles it
    private boolean twoPage;          // landscape shows two columns like an open book
    private float columnWidth, gutter;
    private final Paint foldPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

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
        boolean landscape = w > h;
        padX = Math.min(28 * density, w * .075f);
        // Reading goes edge to edge: landscape keeps only a hair of margin top and bottom.
        contentTop = (landscape ? 14 : 32) * density;
        footerBaseline = h - (landscape ? 6 : 16) * density;
        // Cap the measure so a tablet line never stretches past a comfortable reading width.
        contentWidth = Math.min(Math.max(40 * density, w - 2 * padX), 640 * density);
        contentLeft = (w - contentWidth) / 2f;
        contentHeight = Math.max(60 * density, h - contentTop - (landscape ? 18 : 30) * density);
        float candidateGutter = Math.max(18 * density, w * .04f);
        float candidateColumn = (contentWidth - candidateGutter) / 2f;
        // Two columns only when each still holds a comfortable line and one column would be too wide.
        twoPage = landscape && candidateColumn >= 280 * density && contentWidth > 480 * density;
        gutter = twoPage ? candidateGutter : 0f;
        columnWidth = twoPage ? candidateColumn : contentWidth;
        // Honour the system font scale up to 1.3x; beyond that small screens lose too many characters per line.
        float fontScale = Math.min(1.3f, scaledDensity / density);
        body.setTextSize(18 * density * fontScale);
        Paint.FontMetrics fm = body.getFontMetrics();
        float lineHeight = (fm.descent - fm.ascent) + 6 * density;
        float baseline = -fm.ascent + 3 * density;
        float gap = 7 * density;
        pageLayout = new PageLayout(body, columnWidth, contentHeight, lineHeight, gap, baseline);
        // The worker owns a private Paint: Paint is not safe to measure from two threads at once.
        PageLayout worker = new PageLayout(new TextPaint(body), columnWidth, contentHeight, lineHeight, gap, baseline);
        PAGINATOR.execute(new PaginationTask(text, worker, anchor, generation, mine, this));
        invalidate();
    }

    @Override public void onPages(int[] starts, int count, boolean complete) {
        pageStarts = starts; pageCount = count; this.complete = complete;
        page = pageContaining(anchor);
        if (twoPage) page -= page % 2; // a spread always starts on its left page
        if (pageCount > 0) anchor = pageStarts[page]; // keep the saved position in step with what is shown
        showPage();
    }

    private int spreadOf(int pageIndex) { return twoPage ? pageIndex / 2 : pageIndex; }

    private int spreadCount() { return twoPage ? (pageCount + 1) / 2 : pageCount; }

    private int pageOfSpread(int spread) { return twoPage ? spread * 2 : spread; }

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
        int end = pageLayout.pageEnd;
        if (twoPage && page + 1 < pageCount) {
            pageLayout.layout(text, pageStarts[page + 1]);
            end = pageLayout.pageEnd;
        }
        setContentDescription(text.substring(pageStarts[page], Math.max(pageStarts[page], end)));
        invalidate();
    }

    boolean goTo(int targetSpread) {
        int target = pageOfSpread(targetSpread);
        if (targetSpread < 0 || targetSpread >= spreadCount() || target == page) return false;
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
        drawColumn(c, page, contentLeft);
        if (twoPage && page + 1 < pageCount) {
            drawColumn(c, page + 1, contentLeft + columnWidth + gutter);
            drawFold(c);
        }
        if (chromeVisible) {
            String indicator = twoPage && page + 1 < pageCount
                    ? (page + 1) + "–" + (page + 2)
                    : (page + 1) + "";
            if (complete) indicator += " / " + pageCount;
            c.drawText(indicator + "  ·  " + Math.round(getFraction() * 100) + "%",
                    getWidth() / 2f, footerBaseline, chrome);
        }
    }

    private void drawColumn(Canvas c, int pageIndex, float x) {
        pageLayout.layout(text, pageStarts[pageIndex]);
        for (int i = 0; i < pageLayout.count; i++) {
            c.drawText(text, pageLayout.starts[i], pageLayout.ends[i], x,
                    contentTop + pageLayout.baselines[i], body);
        }
    }

    /** Soft fold down the middle of an open book, so the two columns read as facing pages. */
    private void drawFold(Canvas c) {
        float foldX = contentLeft + columnWidth + gutter * .5f;
        float half = gutter * .5f;
        foldPaint.setShader(new LinearGradient(foldX - half, 0, foldX + half, 0,
                new int[]{0x00000000, colors.dark ? 0x2e000000 : 0x1f5a4a35, 0x00000000},
                new float[]{0f, .5f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(foldX - half, contentTop, foldX + half, contentTop + contentHeight, foldPaint);
        foldPaint.setShader(null);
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
                    chromeVisible = false;
                    goTo(spreadOf(page) + (dx < 0 ? 1 : -1));
                } else if (Math.max(Math.abs(dx), Math.abs(dy)) <= touchSlop) {
                    float x = event.getX() / Math.max(1, getWidth());
                    if (x < .35f) { chromeVisible = false; goTo(spreadOf(page) - 1); }
                    else if (x > .65f) { chromeVisible = false; goTo(spreadOf(page) + 1); }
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
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return goTo(spreadOf(page) + 1);
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return goTo(spreadOf(page) - 1);
        return super.performAccessibilityAction(action, arguments);
    }
}
