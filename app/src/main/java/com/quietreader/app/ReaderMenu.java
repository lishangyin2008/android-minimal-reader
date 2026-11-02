package com.quietreader.app;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.animation.ValueAnimator;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Floating bottom reader menu. A plain overlay view added next to ReaderView (not a Dialog). The card is a flat
 * solid surface with a hairline border; the home page is Compose (RikkaUI buttons, Miuix slider) and the
 * sub-pages (directory, layout, theme, bookmarks) are hosted in the same card. Tapping outside dismisses it.
 */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic view requires its host and colors.
final class ReaderMenu extends FrameLayout {
    interface Host {
        void onDismissRequested();
        void onPreviousChapter();
        void onNextChapter();
        /** Called once when the reader finishes choosing a position; {@code fraction} is 0..1 of the characters. */
        void onSeek(float fraction);
        /** Chapter (or book) label shown while the seek bar is being dragged. */
        String chapterAt(float fraction);
        void onDirectory();
        void onLayout();
        void onTheme();
        void onBookmark();
    }

    private final float density;
    private final Host host;
    private final FrameLayout card;
    private final ScrollView scroll;
    private View home;
    private Palette palette;
    private final ReaderMenuState state;
    private Runnable pageBack;
    private ValueAnimator resize;
    private int maximumCardHeight;

    ReaderMenu(Context context, View backdrop, Palette palette, int ink, int muted,
               String chapterLabel, float fraction, boolean hasPrevious, boolean hasNext, Host host) {
        super(context);
        this.host = host;
        this.palette = palette;
        density = context.getResources().getDisplayMetrics().density;
        // A flat scrim separates the reading page from the card; no blur, no refraction.
        setBackgroundColor(palette.dark ? 0x99070d0b : 0x66313b35);
        setClickable(true);
        setContentDescription("关闭阅读菜单");
        setOnClickListener(v -> host.onDismissRequested());

        card = new FrameLayout(context);
        card.setClickable(true);
        card.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (android.os.Build.VERSION.SDK_INT >= 28) setAccessibilityPaneTitle("阅读菜单");
        applyCardSurface();

        state = new ReaderMenuState(palette, chapterLabel, fraction, hasPrevious, hasNext);
        home = ReaderMenuFactory.home(context, state, new ReaderMenuActions() {
            @Override public void dismiss() { host.onDismissRequested(); }
            @Override public void previous() { host.onPreviousChapter(); }
            @Override public void next() { host.onNextChapter(); }
            @Override public void seek(float value) { host.onSeek(value); }
            @Override public String chapterAt(float value) { return host.chapterAt(value); }
            @Override public void directory() { host.onDirectory(); }
            @Override public void layout() { host.onLayout(); }
            @Override public void theme() { host.onTheme(); }
            @Override public void bookmark() { host.onBookmark(); }
        });

        // Short landscape screens and large fonts scroll instead of clipping the card.
        scroll = new ScrollView(context);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        scroll.addView(home, new ViewGroup.LayoutParams(-1, -2));
        card.addView(scroll, new FrameLayout.LayoutParams(-1, -2));

        LayoutParams cardParams = new LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cardParams.setMargins(dp(12), dp(12), dp(12), dp(12));
        addView(card, cardParams);
    }

    private void applyCardSurface() {
        GradientDrawable surface = new GradientDrawable();
        surface.setColor(palette.paper);
        surface.setCornerRadius(dp(20));
        surface.setStroke(dp(1), palette.dark ? 0x33e7e5de : 0x29303731);
        card.setBackground(surface);
        card.setElevation(0f);
    }

    /** Slides the card up from the bottom edge. */
    void animateIn() {
        card.setAlpha(0f);
        card.setTranslationY(dp(28));
        card.animate().alpha(1f).translationY(0)
                .setInterpolator(new DecelerateInterpolator(2f)).setDuration(220).start();
    }

    void cancelAnimation() {
        card.animate().cancel(); scroll.animate().cancel();
        if (resize != null) { resize.cancel(); resize = null; }
    }

    /** The same shell grows around each page; no secondary windows are created. */
    void showPage(String title, View body, Runnable back) {
        pageBack = back;
        int ink = palette.ink;
        LinearLayout page = new LinearLayout(getContext());
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(14), dp(20), dp(22));
        LinearLayout header = new LinearLayout(getContext());
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(headerButton("‹", "返回上一级", ink, () -> { if (pageBack != null) pageBack.run(); }),
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView heading = new TextView(getContext());
        heading.setText(title); heading.setTextSize(20); heading.setTextColor(ink);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setPadding(dp(14), 0, dp(8), 0);
        heading.setAccessibilityHeading(true);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        header.addView(headerButton("×", "关闭阅读菜单", ink, host::onDismissRequested),
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        page.addView(header, new LinearLayout.LayoutParams(-1, -2));
        if (body.getParent() instanceof ViewGroup) ((ViewGroup)body.getParent()).removeView(body);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, -2);
        bodyParams.topMargin = dp(16);
        page.addView(body, bodyParams);
        setAccessibilityPaneTitle(title);
        swapPage(page);
    }

    private TextView headerButton(String glyph, String description, int ink, Runnable action) {
        TextView button = new TextView(getContext());
        button.setText(glyph); button.setTextSize(28); button.setTextColor(ink);
        button.setGravity(Gravity.CENTER);
        button.setContentDescription(description);
        button.setClickable(true); button.setFocusable(true);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    void showHome() {
        pageBack = null;
        setAccessibilityPaneTitle("阅读菜单");
        swapPage(home);
    }

    boolean handleBack() {
        if (pageBack == null) return false;
        pageBack.run();
        return true;
    }

    /** The reading theme changed: recolour scrim, card and the Compose home page. */
    void refreshMaterial(Palette next) {
        palette = next;
        state.setPalette(next);
        setBackgroundColor(next.dark ? 0x99070d0b : 0x66313b35);
        applyCardSurface();
    }

    private void swapPage(View page) {
        cancelAnimation();
        int oldHeight = card.getHeight();
        scroll.removeAllViews();
        if (page.getParent() instanceof ViewGroup) ((ViewGroup) page.getParent()).removeView(page);
        scroll.addView(page, new ViewGroup.LayoutParams(-1, -2));
        scroll.scrollTo(0, 0);
        int width = card.getWidth();
        if (width <= 0) { requestLayout(); return; }
        page.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int target = Math.min(page.getMeasuredHeight(), maximumCardHeight);
        LayoutParams lp = (LayoutParams)card.getLayoutParams();
        lp.height = oldHeight; card.setLayoutParams(lp);
        scroll.setAlpha(.35f); scroll.setTranslationY(dp(8));
        scroll.animate().alpha(1).translationY(0).setDuration(200).start();
        resize = ValueAnimator.ofInt(oldHeight, Math.max(dp(100), target));
        resize.setDuration(240); resize.setInterpolator(new DecelerateInterpolator(2f));
        resize.addUpdateListener(a -> {
            LayoutParams p = (LayoutParams)card.getLayoutParams();
            p.height = (int)a.getAnimatedValue(); card.setLayoutParams(p);
        });
        resize.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                LayoutParams p = (LayoutParams)card.getLayoutParams();
                p.height = ViewGroup.LayoutParams.WRAP_CONTENT; card.setLayoutParams(p);
            }
        });
        resize.start();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        // Keep the floating card a comfortable width on tablets and landscape screens.
        LayoutParams params = (LayoutParams) card.getLayoutParams();
        int available = MeasureSpec.getSize(widthSpec) - dp(24);
        params.width = available > dp(560) ? dp(560) : ViewGroup.LayoutParams.MATCH_PARENT;
        maximumCardHeight = Math.max(dp(100), MeasureSpec.getSize(heightSpec) - dp(48));
        super.onMeasure(widthSpec, heightSpec);
        if (card.getMeasuredHeight() > maximumCardHeight) {
            card.measure(MeasureSpec.makeMeasureSpec(card.getMeasuredWidth(), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(maximumCardHeight, MeasureSpec.AT_MOST));
        }
    }

    private int dp(int value) { return Math.round(value * density); }
}
