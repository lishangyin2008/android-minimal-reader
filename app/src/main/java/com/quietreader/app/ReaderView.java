package com.quietreader.app;

import android.content.Context;
import android.content.SharedPreferences;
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
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.SeekBar;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Paginated plain-text page view. Draws one page at a time; page boundaries are computed lazily on a
 * background thread from the real view size, and the reading position is kept as a character offset.
 * No persistent chrome: the middle tap opens chapter/layout controls and reveals page information.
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

    /** Reader-only colors. The shared Palette stays untouched so the rest of the app keeps following the system. */
    private static final class Theme {
        final boolean dark;
        final int paper, ink, muted;
        Theme(boolean dark, int paper, int ink, int muted) {
            this.dark = dark; this.paper = paper; this.ink = ink; this.muted = muted;
        }
        static Theme of(Palette palette) { return new Theme(palette.dark, palette.paper, palette.ink, palette.muted); }
    }

    private static final int THEME_SYSTEM = 0, THEME_LIGHT = 1, THEME_DARK = 2, THEME_WARM = 3;
    private static final int MAX_BOOKMARKS = 200;

    private static final class Bookmark {
        final int offset;
        final String label;
        Bookmark(int offset, String label) { this.offset = offset; this.label = label; }
    }

    private final Palette systemPalette;
    private Theme colors;
    private int themeMode;
    private final Listener listener;
    private final SharedPreferences bookmarkPreferences;
    private String bookId;            // SHA-256 of title + text, computed lazily; the book itself is never stored
    private ReaderMenu menu;
    private int accessibilityBeforeMenu;
    private final TextPaint body = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chrome = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final AtomicInteger generation = new AtomicInteger();
    private final float density, scaledDensity, touchSlop;
    private final SharedPreferences preferences;
    private Context controlsContext;
    private int fontSize, lineSpacing, margin;
    private List<ChapterIndex.Entry> chapters = java.util.Collections.emptyList();
    private int paginationAnchor;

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
        super(context); this.systemPalette = colors; this.listener = listener;
        density = getResources().getDisplayMetrics().density;
        scaledDensity = getResources().getDisplayMetrics().scaledDensity;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        preferences = context.getSharedPreferences("reading_layout", Context.MODE_PRIVATE);
        bookmarkPreferences = context.getSharedPreferences("reader_bookmarks", Context.MODE_PRIVATE);
        themeMode = Math.max(THEME_SYSTEM, Math.min(THEME_WARM, preferences.getInt("reader_theme", THEME_SYSTEM)));
        fontSize = Math.max(14, Math.min(30, preferences.getInt("font_size", 18)));
        lineSpacing = Math.max(0, Math.min(16, preferences.getInt("line_spacing", 6)));
        margin = Math.max(12, Math.min(40, preferences.getInt("margin", 28)));
        body.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        chrome.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        chrome.setTextSize(11 * scaledDensity); chrome.setLetterSpacing(.08f);
        applyTheme();
        setClickable(true); setFocusable(true);
    }

    void setBook(String title, String text, int offset, long stableBookId) {
        dismissControls();
        this.title = title; this.text = text;
        bookId = stableBookId >= 0 ? "book_" + stableBookId : null;
        chapters = ChapterIndex.scan(text);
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
        dismissControls();
        generation.incrementAndGet(); // drop any in-flight pagination
        pageCount = 0; complete = false;
        super.onDetachedFromWindow();
    }

    /** (Re)computes the page geometry and restarts background pagination for the current size and text. */
    private void paginate() {
        int mine = generation.incrementAndGet();
        paginationAnchor = anchor;
        pageCount = 0; complete = false; pageStarts = new int[0]; page = 0;
        pageLayout = null;
        int w = getWidth(), h = getHeight();
        if (text.isEmpty() || w <= 0 || h <= 0) { invalidate(); return; }
        boolean landscape = w > h;
        padX = Math.min(margin * density, w * .12f);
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
        body.setTextSize(fontSize * density * fontScale);
        Paint.FontMetrics fm = body.getFontMetrics();
        float lineHeight = (fm.descent - fm.ascent) + lineSpacing * density;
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
        page = pageContaining(paginationAnchor);
        if (twoPage) page -= page % 2; // a spread always starts on its left page
        if (pageCount > 0) anchor = pageStarts[page]; // keep the saved position in step with what is shown
        showPage();
        listener.onPositionChanged(anchor, getFraction());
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
        paginationAnchor = anchor;
        showPage();
        listener.onPositionChanged(anchor, getFraction());
        return true;
    }

    /** MainActivity lets Back dismiss the current reader panel before leaving the book. */
    boolean dismissControls() {
        boolean dismissed = false;
        if (menu != null) {
            menu.cancelAnimation();
            android.view.ViewParent parent = menu.getParent();
            if (parent instanceof ViewGroup) ((ViewGroup) parent).removeView(menu);
            menu = null; dismissed = true;
            setImportantForAccessibility(accessibilityBeforeMenu);
        }
        return dismissed;
    }

    boolean handleControlsBack() {
        if (menu == null) return false;
        if (!menu.handleBack()) dismissControls();
        return true;
    }

    private void menuHome() { if (menu != null) menu.showHome(); }

    private void menuPage(String title, View content, Runnable back) {
        if (menu != null) menu.showPage(title, content, back);
    }

    private void applyTheme() {
        colors = themeMode == THEME_LIGHT ? Theme.of(new Palette(false))
                : themeMode == THEME_DARK ? Theme.of(new Palette(true))
                : themeMode == THEME_WARM ? new Theme(false, 0xFFF1E3C6, 0xFF4A3B2A, 0xFF8A7A5E)
                : Theme.of(systemPalette);
        controlsContext = getContext();
        body.setColor(colors.ink);
        chrome.setColor(colors.muted);
        invalidate();
    }

    private int chapterIndexAt(int offset) {
        int current = -1;
        for (int i = 0; i < chapters.size() && chapters.get(i).offset <= offset; i++) current = i;
        return current;
    }

    private String chapterLabelAt(int offset) {
        int index = chapterIndexAt(offset);
        return index >= 0 ? chapters.get(index).title : title;
    }

    private int offsetOfFraction(float fraction) {
        return (int) Math.min(Math.max(0, text.length() - 1), (long) (text.length() * (double) fraction));
    }

    private String positionLabel() {
        return (pageCount == 0 ? "正在排版" : "第 " + (page + 1) + (complete ? " / " + pageCount : "") + " 页")
                + " · " + Math.round(getFraction() * 100) + "%";
    }

    private void showControls() {
        dismissControls();
        if (text.isEmpty() || !(getParent() instanceof FrameLayout)) return;
        FrameLayout parent = (FrameLayout) getParent();
        // Never capture a menu into its own BlurTarget.
        if (parent instanceof eightbitlab.com.blurview.BlurTarget) {
            if (!(parent.getParent() instanceof FrameLayout)) return;
            parent = (FrameLayout) parent.getParent();
        }
        int current = chapterIndexAt(anchor);
        menu = new ReaderMenu(getContext(), this, new Palette(colors.dark), colors.ink, colors.muted,
                chapterLabelAt(anchor), getFraction(), current > 0, current + 1 < chapters.size(),
                new ReaderMenu.Host() {
                    @Override public void onDismissRequested() { dismissControls(); }
                    @Override public void onPreviousChapter() {
                        int index = chapterIndexAt(anchor) - 1;
                        if (index < 0) return;
                        int offset = chapters.get(index).offset;
                        dismissControls(); jumpToOffset(offset);
                    }
                    @Override public void onNextChapter() {
                        int index = chapterIndexAt(anchor) + 1;
                        if (index >= chapters.size()) return;
                        int offset = chapters.get(index).offset;
                        dismissControls(); jumpToOffset(offset);
                    }
                    @Override public void onSeek(float fraction) {
                        dismissControls(); jumpToOffset(offsetOfFraction(fraction));
                    }
                    @Override public String chapterAt(float fraction) {
                        return chapterLabelAt(offsetOfFraction(fraction));
                    }
                    @Override public void onDirectory() { showChapters(); }
                    @Override public void onLayout() { showLayoutSettings(); }
                    @Override public void onTheme() { showThemeChoice(); }
                    @Override public void onBookmark() { showBookmarks(); }
                });
        parent.addView(menu, new FrameLayout.LayoutParams(-1, -1));
        accessibilityBeforeMenu = getImportantForAccessibility();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        menu.animateIn();
    }

    private void showThemeChoice() {
        LinearLayout content = panel();
        content.addView(label("选择纸张与光线，让阅读安静下来。", 13, true));
        String[] names = {"跟随系统", "明亮", "暗色", "暖纸"};
        int[] papers = {systemPalette.paper, 0xfffbf7ee, 0xff242925, 0xfff1e3c6};
        int[] inks = {systemPalette.ink, 0xff303731, 0xffe7e5de, 0xff4a3b2a};
        for (int rowIndex = 0; rowIndex < 2; rowIndex++) {
            LinearLayout row = new LinearLayout(controlsContext);
            for (int column = 0; column < 2; column++) {
                final int choice = rowIndex * 2 + column;
                TextView tile = label("阅 读\n\n" + names[choice] + (themeMode == choice ? "  ✓" : ""), 16, false);
                tile.setTextColor(inks[choice]);
                tile.setTypeface(Typeface.create("serif", Typeface.NORMAL));
                tile.setPadding(dp(18), dp(18), dp(12), dp(18));
                tile.setMinHeight(dp(124));
                tile.setBackground(surface(papers[choice], themeMode == choice ? accent() : 0x22808080, 20));
                tile.setContentDescription(names[choice] + (themeMode == choice ? "，已选中" : ""));
                tile.setSelected(themeMode == choice);
                press(tile, () -> {
                    themeMode = choice;
                    preferences.edit().putInt("reader_theme", themeMode).apply();
                    applyTheme();
                    if (menu != null) menu.refreshMaterial(new Palette(colors.dark));
                    showThemeChoice();
                });
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
                params.setMargins(column == 0 ? 0 : dp(6), dp(10), column == 0 ? dp(6) : 0, 0);
                row.addView(tile, params);
            }
            content.addView(row);
        }
        menuPage("阅读主题", content, this::menuHome);
    }

    private String bookId() {
        if (bookId != null) return bookId;
        try {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            digest.update(title.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            for (int start = 0; start < text.length();) {
                int end = Math.min(text.length(), start + 32768);
                if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
                digest.update(text.substring(start, end).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                start = end;
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", b));
            bookId = hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e); // required on every Android release
        }
        return bookId;
    }

    /** Stored as one "offset TAB label" line per bookmark; entries outside the current text are dropped. */
    private List<Bookmark> loadBookmarks() {
        List<Bookmark> list = new java.util.ArrayList<>();
        String raw = bookmarkPreferences.getString("bm_" + bookId(), "");
        for (String line : raw.split("\n")) {
            int tab = line.indexOf('\t');
            if (tab <= 0) continue;
            try {
                int offset = Integer.parseInt(line.substring(0, tab));
                if (offset >= 0 && offset < text.length()) list.add(new Bookmark(offset, line.substring(tab + 1)));
            } catch (NumberFormatException ignored) { /* skip corrupt entry */ }
        }
        return list;
    }

    private void saveBookmarks(List<Bookmark> list) {
        String key = "bm_" + bookId();
        if (list.isEmpty()) { bookmarkPreferences.edit().remove(key).apply(); return; }
        StringBuilder raw = new StringBuilder();
        for (Bookmark mark : list) raw.append(mark.offset).append('\t').append(mark.label).append('\n');
        bookmarkPreferences.edit().putString(key, raw.toString()).apply();
    }

    private String addBookmark() {
        List<Bookmark> list = loadBookmarks();
        for (Bookmark mark : list) {
            if (mark.offset == anchor) {
                return "此位置已有书签";
            }
        }
        if (list.size() >= MAX_BOOKMARKS) {
            return "书签已满，请先删除不需要的书签";
        }
        String label = (chapterLabelAt(anchor) + " · " + Math.round(getFraction() * 100) + "%")
                .replaceAll("[\\t\\r\\n]+", " ");
        list.add(new Bookmark(anchor, label));
        java.util.Collections.sort(list, (a, b) -> Integer.compare(a.offset, b.offset));
        saveBookmarks(list);
        return "已保存当前位置";
    }

    private void showBookmarks() {
        showBookmarks("记录值得再读的地方。");
    }

    private void showBookmarks(String feedback) {
        if (text.isEmpty()) return;
        LinearLayout content = panel();
        TextView status = label(feedback, 13, true);
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(status);
        content.addView(action("＋  添加当前位置", true, () -> showBookmarks(addBookmark())), spaced());
        LinearLayout list = new LinearLayout(controlsContext);
        list.setOrientation(LinearLayout.VERTICAL);
        fillBookmarks(list, loadBookmarks());
        content.addView(list, spaced());
        menuPage("书签", content, this::menuHome);
    }

    private void fillBookmarks(LinearLayout list, List<Bookmark> marks) {
        list.removeAllViews();
        if (marks.isEmpty()) {
            TextView empty = label("还没有书签\n\n将喜欢的段落留在这里，下次一触即达。", 15, true);
            empty.setPadding(dp(14), dp(26), dp(14), dp(26));
            list.addView(empty);
            return;
        }
        int minimum = Math.round(48 * density);
        for (Bookmark mark : marks) {
            LinearLayout row = new LinearLayout(controlsContext);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(6), dp(6), dp(6));
            row.setBackground(surface(colors.dark ? 0xff363e39 : 0xfff1f1ea, 0x18808080, 16));
            TextView label = label(mark.label, 15, false);
            label.setMinHeight(minimum);
            label.setGravity(android.view.Gravity.CENTER_VERTICAL);
            label.setContentDescription("跳转到书签：" + mark.label);
            label.setClickable(true);
            label.setOnClickListener(v -> { dismissControls(); jumpToOffset(mark.offset); });
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView delete = action("删除", false, () -> {
                List<Bookmark> rest = new java.util.ArrayList<>(marks);
                rest.remove(mark);
                saveBookmarks(rest);
                showBookmarks("已删除书签");
            });
            delete.setMinWidth(minimum);
            delete.setMinHeight(minimum);
            delete.setGravity(android.view.Gravity.CENTER);
            delete.setContentDescription("删除书签：" + mark.label);
            delete.setClickable(true);
            row.addView(delete, new LinearLayout.LayoutParams(-2, -2));
            list.addView(row, spaced());
        }
    }

    private void showChapters() {
        LinearLayout content = panel();
        if (chapters.isEmpty()) {
            TextView empty = label("这本书没有识别到章节\n\n你仍然可以按阅读进度寻找位置。", 15, true);
            empty.setPadding(0, dp(20), 0, dp(20));
            content.addView(empty);
            content.addView(action("按进度跳转", true, this::showProgress), spaced());
        } else {
            final int current = chapterIndexAt(anchor);
            content.addView(label("共 " + chapters.size() + " 章 · " + Math.round(getFraction() * 100) + "%", 13, true));
            android.widget.ListView list = new android.widget.ListView(controlsContext);
            list.setDivider(null);
            list.setVerticalScrollBarEnabled(false);
            list.setSelector(new android.graphics.drawable.ColorDrawable(0x00000000));
            list.setAdapter(new android.widget.BaseAdapter() {
                @Override public int getCount() { return chapters.size(); }
                @Override public Object getItem(int position) { return chapters.get(position); }
                @Override public long getItemId(int position) { return position; }
                @Override public View getView(int position, View convert, ViewGroup parent) {
                    TextView row = convert instanceof TextView ? (TextView) convert : label("", 15, false);
                    boolean selected = position == current;
                    row.setText((selected ? "正在阅读  ·  " : "") + chapters.get(position).title);
                    row.setTextColor(selected ? accent() : colors.ink);
                    row.setTypeface(Typeface.create("sans-serif", selected ? Typeface.BOLD : Typeface.NORMAL));
                    row.setPadding(dp(14), dp(16), dp(14), dp(16));
                    row.setMinHeight(dp(56));
                    row.setBackground(surface(selected ? (colors.dark ? 0xff34483c : 0xffe4ece2)
                            : (colors.dark ? 0xff2b332e : 0xfffaf9f4), 0x00000000, 15));
                    row.setSelected(selected);
                    return row;
                }
            });
            list.setOnItemClickListener((parent, view, position, id) -> {
                int offset = chapters.get(position).offset;
                dismissControls(); jumpToOffset(offset);
            });
            content.addView(list, new LinearLayout.LayoutParams(-1, Math.max(dp(140), Math.min(dp(360), (int)(getHeight() * .45f)))));
            list.post(() -> list.setSelection(Math.max(0, current - 1)));
            content.addView(action("按进度跳转", false, this::showProgress), spaced());
        }
        menuPage("章节目录", content, this::menuHome);
    }

    private void jumpToOffset(int offset) {
        anchor = Math.max(0, Math.min(offset, Math.max(0, text.length() - 1)));
        if (anchor > 0 && Character.isLowSurrogate(text.charAt(anchor))) anchor--;
        // Restart at the requested logical anchor even if the old pagination is only partial.
        paginate();
        listener.onPositionChanged(anchor, getFraction());
    }

    private LinearLayout panel() {
        LinearLayout panel = new LinearLayout(controlsContext);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(4), dp(2), dp(4), dp(6));
        return panel;
    }

    private int dp(int value) { return Math.round(value * density); }
    private int accent() { return colors.dark ? 0xffb9d4bf : 0xff3d6550; }

    private android.graphics.drawable.GradientDrawable surface(int fill, int rim, int radius) {
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        shape.setStroke(dp(1), rim);
        return shape;
    }

    private TextView label(String text, int size, boolean muted) {
        TextView view = new TextView(controlsContext);
        view.setText(text); view.setTextSize(size);
        view.setTextColor(muted ? colors.muted : colors.ink);
        view.setLineSpacing(dp(3), 1);
        return view;
    }

    private LinearLayout.LayoutParams spaced() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(10);
        return params;
    }

    private void press(View view, Runnable action) {
        view.setClickable(true); view.setFocusable(true);
        view.setOnClickListener(v -> action.run());
        android.animation.StateListAnimator animator = new android.animation.StateListAnimator();
        android.animation.AnimatorSet down = new android.animation.AnimatorSet();
        down.playTogether(android.animation.ObjectAnimator.ofFloat(view, "scaleX", .975f),
                android.animation.ObjectAnimator.ofFloat(view, "scaleY", .975f));
        down.setDuration(110);
        android.animation.AnimatorSet up = new android.animation.AnimatorSet();
        up.playTogether(android.animation.ObjectAnimator.ofFloat(view, "scaleX", 1f),
                android.animation.ObjectAnimator.ofFloat(view, "scaleY", 1f));
        up.setDuration(180);
        animator.addState(new int[]{android.R.attr.state_pressed}, down);
        animator.addState(new int[]{}, up);
        view.setStateListAnimator(animator);
    }

    private TextView action(String title, boolean primary, Runnable click) {
        TextView view = label(title, 14, false);
        view.setGravity(android.view.Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setPadding(dp(16), dp(12), dp(16), dp(12));
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setTextColor(primary ? (colors.dark ? 0xff203326 : 0xfffbfff9) : accent());
        view.setBackground(surface(primary ? accent() : (colors.dark ? 0xff374039 : 0xffe9eee6),
                primary ? 0x40ffffff : 0x18808080, 18));
        press(view, click);
        return view;
    }

    private interface SliderChange { void apply(int value); }

    private void addSlider(LinearLayout panel, String label, int minimum, int maximum, int value,
                           String unit, SliderChange change) {
        TextView caption = label("", 14, false);
        caption.setText(getResources().getString(R.string.reader_slider_value, label, value, unit));
        caption.setTextSize(15);
        panel.addView(caption);
        SeekBar slider = new GlassSlider(controlsContext, new Palette(colors.dark));
        slider.setMax(maximum - minimum);
        slider.setProgress(value - minimum);
        slider.setContentDescription(label);
        panel.addView(slider, new LinearLayout.LayoutParams(-1, Math.round(52 * density)));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                caption.setText(getResources().getString(R.string.reader_slider_value, label, minimum + progress, unit));
                change.apply(minimum + progress);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { change.apply(minimum + bar.getProgress()); }
        });
    }

    private void showLayoutSettings() {
        showLayoutSettings(new int[]{fontSize, lineSpacing, margin});
    }

    private void showLayoutSettings(int[] pending) {
        LinearLayout content = panel();
        TextView preview = label("风穿过树梢，光落在纸上。\n让每一行文字，都有舒展的空间。", pending[0], false);
        preview.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        preview.setBackground(surface(colors.paper, 0x22808080, 18));
        Runnable updatePreview = () -> {
            preview.setTextSize(pending[0]);
            preview.setLineSpacing(dp(pending[1]), 1);
            preview.setPadding(dp(pending[2]), dp(16), dp(pending[2]), dp(16));
        };
        updatePreview.run();
        content.addView(preview, new LinearLayout.LayoutParams(-1, -2));
        TextView caption = label("排版预览", 12, true);
        caption.setPadding(0, dp(8), 0, dp(16));
        content.addView(caption);
        addSlider(content, "字号", 14, 30, pending[0], "", value -> { pending[0] = value; updatePreview.run(); });
        addSlider(content, "行间距", 0, 16, pending[1], "", value -> { pending[1] = value; updatePreview.run(); });
        addSlider(content, "左右留白", 12, 40, pending[2], "", value -> { pending[2] = value; updatePreview.run(); });
        content.addView(action("应用排版", true, () -> {
            fontSize = pending[0]; lineSpacing = pending[1]; margin = pending[2];
            saveLayout(); menuHome();
        }), spaced());
        LinearLayout secondary = new LinearLayout(controlsContext);
        TextView reset = action("恢复默认", false, () -> showLayoutSettings(new int[]{18, 6, 28}));
        TextView cancel = action("取消", false, this::menuHome);
        LinearLayout.LayoutParams left = new LinearLayout.LayoutParams(0, -2, 1);
        left.rightMargin = dp(6);
        secondary.addView(reset, left);
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -2, 1);
        right.leftMargin = dp(6);
        secondary.addView(cancel, right);
        content.addView(secondary, spaced());
        menuPage("字号与排版", content, this::menuHome);
    }

    private void saveLayout() {
        preferences.edit().putInt("font_size", fontSize).putInt("line_spacing", lineSpacing)
                .putInt("margin", margin).apply();
        paginate();
    }

    private void showProgress() {
        LinearLayout panel = panel();
        final int[] percent = {Math.round(getFraction() * 100)};
        TextView destination = label(chapterLabelAt(offsetOfFraction(percent[0] / 100f)), 16, false);
        panel.addView(destination, spaced());
        addSlider(panel, "阅读进度", 0, 100, percent[0], "%", value -> {
            percent[0] = value;
            destination.setText(chapterLabelAt(offsetOfFraction(value / 100f)));
        });
        panel.addView(action("跳转到这里", true, () -> {
            int offset = offsetOfFraction(percent[0] / 100f);
            dismissControls(); jumpToOffset(offset);
        }), spaced());
        panel.addView(action("返回目录", false, this::showChapters), spaced());
        menuPage("跳转进度", panel, this::showChapters);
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
                    else { chromeVisible = true; showControls(); invalidate(); }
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
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, "阅读菜单"));
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        if (action == AccessibilityNodeInfo.ACTION_CLICK) {
            chromeVisible = true; showControls(); invalidate(); return true;
        }
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) return goTo(spreadOf(page) + 1);
        if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) return goTo(spreadOf(page) - 1);
        return super.performAccessibilityAction(action, arguments);
    }
}
