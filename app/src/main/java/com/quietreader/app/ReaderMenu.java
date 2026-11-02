package com.quietreader.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.MotionEvent;
import android.animation.ValueAnimator;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.view.animation.OvershootInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * Floating bottom reader menu. It is a plain overlay view added next to ReaderView (not a Dialog), so the
 * glass materials can sample the reader page behind it. Tapping outside the card dismisses it.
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

    private static final int SEEK_STEPS = 1000;
    private static final int ICON_DIRECTORY = 0, ICON_LAYOUT = 1, ICON_THEME = 2, ICON_BOOKMARK = 3,
            ICON_PREVIOUS = 4, ICON_NEXT = 5;

    private final float density;
    private final Host host;
    private FrameLayout card;
    private final ScrollView scroll;
    private View home;
    private Palette palette;
    private final View backdrop;
    private int ink;
    private Runnable pageBack;
    private ValueAnimator resize;
    private int maximumCardHeight;
    private TextView chapterView, percentView;
    private SeekBar progressSlider;
    private final boolean hasPrevious, hasNext;
    private boolean dragging;
    private int dragStart;

    ReaderMenu(Context context, View backdrop, Palette palette, int ink, int muted,
               String chapterLabel, float fraction, boolean hasPrevious, boolean hasNext, Host host) {
        super(context);
        this.host = host;
        this.palette = palette;
        this.backdrop = backdrop;
        this.ink = ink;
        this.hasPrevious = hasPrevious;
        this.hasNext = hasNext;
        density = context.getResources().getDisplayMetrics().density;
        // A quiet scrim separates the reading page from the crystal surface.
        setBackgroundColor(palette.dark ? 0x74070d0b : 0x42313b35);
        setClickable(true);
        setContentDescription("关闭阅读菜单");
        setOnClickListener(v -> host.onDismissRequested());

        card = GlassMaterials.panel(context, backdrop, palette);
        card.setClickable(true);
        card.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (android.os.Build.VERSION.SDK_INT >= 28) setAccessibilityPaneTitle("阅读菜单");
        card.setElevation(dp(20));

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(24);
        content.setPadding(pad, dp(24), pad, dp(22));
        home = content;

        // Row 1: chapter title and progress percentage.
        LinearLayout info = new LinearLayout(context);
        info.setOrientation(LinearLayout.HORIZONTAL);
        info.setGravity(Gravity.CENTER_VERTICAL);
        chapterView = new TextView(context);
        chapterView.setText(chapterLabel);
        chapterView.setTextColor(ink);
        chapterView.setTextSize(16);
        chapterView.setTypeface(Typeface.create("serif", Typeface.BOLD));
        chapterView.setSingleLine(true);
        chapterView.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(chapterView, new LinearLayout.LayoutParams(0, -2, 1f));
        percentView = new TextView(context);
        percentView.setTextColor(muted);
        percentView.setTextSize(13);
        percentView.setPadding(dp(12), 0, 0, 0);
        percentView.setText(percent(fraction));
        info.addView(percentView, new LinearLayout.LayoutParams(-2, -2));
        content.addView(info, new LinearLayout.LayoutParams(-1, -2));

        // Row 2: previous chapter, seek bar, next chapter.
        LinearLayout seekRow = new LinearLayout(context);
        seekRow.setOrientation(LinearLayout.HORIZONTAL);
        seekRow.setGravity(Gravity.CENTER_VERTICAL);
        View previous = iconButton(context, backdrop, palette, ICON_PREVIOUS, ink, "上一章", hasPrevious,
                host::onPreviousChapter);
        seekRow.addView(previous, new LinearLayout.LayoutParams(dp(48), dp(48)));
        SeekBar seek = new GlassSlider(context, palette);
        progressSlider = seek;
        seek.setMax(SEEK_STEPS);
        seek.setProgress(Math.round(Math.max(0f, Math.min(1f, fraction)) * SEEK_STEPS));
        seek.setContentDescription("阅读进度");
        int accent = palette.dark ? 0xff9db9a1 : 0xff446b54;
        seek.setProgressTintList(ColorStateList.valueOf(accent));
        seek.setThumbTintList(ColorStateList.valueOf(accent));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf((muted & 0x00FFFFFF) | 0x55000000));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                float f = progress / (float) SEEK_STEPS;
                chapterView.setText(host.chapterAt(f));
                percentView.setText(percent(f));
                // Keyboard/TalkBack can adjust repeatedly, then activate the percentage to confirm.
                if (fromUser && !dragging) percentView.setContentDescription("跳转到 " + percent(f));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {
                dragging = true; dragStart = bar.getProgress();
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                if (bar.getProgress() != dragStart) host.onSeek(bar.getProgress() / (float) SEEK_STEPS);
            }
        });
        percentView.setMinHeight(dp(48));
        percentView.setMinWidth(dp(48));
        percentView.setGravity(Gravity.CENTER);
        percentView.setFocusable(true);
        percentView.setContentDescription("阅读进度 " + percent(fraction) + "，调整后点击跳转");
        final int initialProgress = seek.getProgress();
        percentView.setOnClickListener(v -> {
            if (seek.getProgress() != initialProgress) host.onSeek(seek.getProgress() / (float) SEEK_STEPS);
        });
        LinearLayout.LayoutParams seekParams = new LinearLayout.LayoutParams(0, dp(48), 1f);
        seekParams.setMargins(dp(6), 0, dp(6), 0);
        seekRow.addView(seek, seekParams);
        View next = iconButton(context, backdrop, palette, ICON_NEXT, ink, "下一章", hasNext, host::onNextChapter);
        seekRow.addView(next, new LinearLayout.LayoutParams(dp(48), dp(48)));
        LinearLayout.LayoutParams seekRowParams = new LinearLayout.LayoutParams(-1, -2);
        seekRowParams.topMargin = dp(8);
        content.addView(seekRow, seekRowParams);

        // Row 3: four equally spaced actions.
        LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        addAction(actions, backdrop, palette, ICON_DIRECTORY, ink, "目录", "章节目录", host::onDirectory);
        addAction(actions, backdrop, palette, ICON_LAYOUT, ink, "排版", "字号与排版", host::onLayout);
        addAction(actions, backdrop, palette, ICON_THEME, ink, "主题", "阅读主题", host::onTheme);
        addAction(actions, backdrop, palette, ICON_BOOKMARK, ink, "书签", "书签", host::onBookmark);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(-1, -2);
        actionsParams.topMargin = dp(10);
        content.addView(actions, actionsParams);

        // Short landscape screens and large fonts scroll instead of clipping the card.
        scroll = new ScrollView(context);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(OVER_SCROLL_NEVER);
        scroll.addView(content, new ViewGroup.LayoutParams(-1, -2));
        card.addView(scroll, new FrameLayout.LayoutParams(-1, -2));

        LayoutParams cardParams = new LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        cardParams.setMargins(dp(12), dp(12), dp(12), dp(12));
        addView(card, cardParams);
    }

    /** Slides the card up from the bottom edge. */
    void animateIn() {
        card.setAlpha(0f);
        card.setTranslationY(dp(38));
        card.setScaleX(.96f); card.setScaleY(.96f);
        card.animate().alpha(1f).translationY(0).scaleX(1f).scaleY(1f)
                .setInterpolator(new OvershootInterpolator(.65f)).setDuration(340).start();
    }

    void cancelAnimation() {
        card.animate().cancel(); scroll.animate().cancel();
        if (resize != null) { resize.cancel(); resize = null; }
    }

    /** The same crystal shell grows around each page; no secondary windows are created. */
    void showPage(String title, View body, Runnable back) {
        pageBack = back;
        LinearLayout page = new LinearLayout(getContext());
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(14), dp(20), dp(22));
        LinearLayout header = new LinearLayout(getContext());
        header.setGravity(Gravity.CENTER_VERTICAL);
        View previous = iconButton(getContext(), backdrop, palette, ICON_PREVIOUS, ink,
                "返回上一级", true, () -> { if (pageBack != null) pageBack.run(); });
        header.addView(previous, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView heading = new TextView(getContext());
        heading.setText(title); heading.setTextSize(20); heading.setTextColor(ink);
        heading.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        heading.setPadding(dp(14), 0, dp(8), 0);
        heading.setAccessibilityHeading(true);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        TextView close = new TextView(getContext());
        close.setText("×"); close.setTextSize(26); close.setTextColor(ink);
        close.setGravity(Gravity.CENTER); close.setContentDescription("关闭阅读菜单");
        close.setOnClickListener(v -> host.onDismissRequested());
        header.addView(close, new LinearLayout.LayoutParams(dp(48), dp(48)));
        page.addView(header, new LinearLayout.LayoutParams(-1, -2));
        if (body.getParent() instanceof ViewGroup) ((ViewGroup)body.getParent()).removeView(body);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, -2);
        bodyParams.topMargin = dp(16);
        page.addView(body, bodyParams);
        setAccessibilityPaneTitle(title);
        swapPage(page);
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

    /** Rebuild both material and retained home widgets when the reading theme changes. */
    void refreshMaterial(Palette next) {
        cancelAnimation();
        palette = next; ink = next.ink;
        setBackgroundColor(next.dark ? 0x74070d0b : 0x42313b35);
        ReaderMenu replacement = new ReaderMenu(getContext(), backdrop, next, next.ink, next.muted,
                chapterView.getText().toString(), progressSlider.getProgress()/(float)SEEK_STEPS,
                hasPrevious, hasNext, host);
        replacement.scroll.removeView(replacement.home);
        boolean showingHome = pageBack == null;
        home = replacement.home;
        chapterView = replacement.chapterView; percentView = replacement.percentView;
        progressSlider = replacement.progressSlider;
        LayoutParams params = (LayoutParams)card.getLayoutParams();
        params.height = ViewGroup.LayoutParams.WRAP_CONTENT;
        card.removeView(scroll); removeView(card);
        card = GlassMaterials.panel(getContext(), backdrop, next);
        card.setClickable(true); card.setElevation(dp(20));
        card.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(scroll, new FrameLayout.LayoutParams(-1,-2));
        addView(card, params);
        if (showingHome) showHome();
    }

    private void swapPage(View page) {
        cancelAnimation();
        int oldHeight = card.getHeight();
        scroll.removeAllViews();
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
        scroll.animate().alpha(1).translationY(0).setDuration(240).start();
        resize = ValueAnimator.ofInt(oldHeight, Math.max(dp(100), target));
        resize.setDuration(300); resize.setInterpolator(new DecelerateInterpolator(2f));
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

    private void addAction(LinearLayout row, View backdrop, Palette palette, int icon, int ink,
                           String label, String description, Runnable action) {
        FrameLayout button = GlassMaterials.button(getContext(), backdrop, palette);
        LinearLayout inner = new LinearLayout(getContext());
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setGravity(Gravity.CENTER);
        inner.setPadding(dp(2), dp(8), dp(2), dp(8));
        IconView iconView = new IconView(getContext(), icon, ink);
        inner.addView(iconView, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView text = new TextView(getContext());
        text.setText(label);
        text.setTextColor(ink);
        text.setTextSize(12);
        text.setGravity(Gravity.CENTER);
        text.setMaxLines(2);
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(-2, -2);
        textParams.topMargin = dp(4);
        inner.addView(text, textParams);
        iconView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(inner, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        makePressable(button, ink, description, true, action);
        button.setMinimumHeight(dp(64));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1f);
        params.setMargins(dp(3), 0, dp(3), 0);
        row.addView(button, params);
    }

    private View iconButton(Context context, View backdrop, Palette palette, int icon, int ink,
                            String description, boolean enabled, Runnable action) {
        FrameLayout button = GlassMaterials.button(context, backdrop, palette);
        IconView iconView = new IconView(context, icon, ink);
        iconView.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER);
        button.addView(iconView, params);
        makePressable(button, ink, description, enabled, action);
        return button;
    }

    private void makePressable(FrameLayout button, int ink, String description, boolean enabled, Runnable action) {
        button.setClickable(true);
        button.setFocusable(true);
        button.setContentDescription(description);
        button.setEnabled(enabled);
        button.setAlpha(enabled ? 1f : .38f);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFF000000);
        mask.setCornerRadius(dp(18));
        button.setForeground(new RippleDrawable(
                ColorStateList.valueOf((ink & 0x00FFFFFF) | 0x28000000), null, mask));
        button.setOnTouchListener((v, event) -> {
            if (!v.isEnabled()) return false;
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                v.animate().scaleX(.94f).scaleY(.94f).setDuration(100).start();
            } else if (event.getActionMasked() == MotionEvent.ACTION_UP
                    || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                v.animate().scaleX(1f).scaleY(1f).setInterpolator(new OvershootInterpolator(1.2f))
                        .setDuration(260).start();
            }
            return false;
        });
        if (enabled) button.setOnClickListener(v -> action.run());
    }

    private static String percent(float fraction) {
        return Math.round(Math.max(0f, Math.min(1f, fraction)) * 100) + "%";
    }

    private int dp(int value) { return Math.round(value * density); }

    /** Line icons drawn on a 24-unit grid so they stay crisp at any density. */
    private static final class IconView extends View {
        private final int type;
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final RectF oval = new RectF();

        IconView(Context context, int type, int color) {
            super(context);
            this.type = type;
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(color);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(color);
        }

        @Override protected void onDraw(Canvas c) {
            float s = Math.min(getWidth(), getHeight()) / 24f;
            c.save();
            c.translate((getWidth() - 24 * s) / 2f, (getHeight() - 24 * s) / 2f);
            c.scale(s, s);
            stroke.setStrokeWidth(1.8f);
            path.reset();
            switch (type) {
                case ICON_DIRECTORY:
                    for (int i = 0; i < 3; i++) {
                        float y = 6 + 6 * i;
                        c.drawLine(9.5f, y, 20.5f, y, stroke);
                        c.drawCircle(4.8f, y, 1.2f, fill);
                    }
                    break;
                case ICON_LAYOUT:
                    path.moveTo(2.5f, 19f); path.lineTo(8.5f, 5f); path.lineTo(14.5f, 19f);
                    c.drawPath(path, stroke);
                    c.drawLine(4.7f, 14f, 12.3f, 14f, stroke);
                    path.reset();
                    path.moveTo(15f, 19f); path.lineTo(18.5f, 11f); path.lineTo(22f, 19f);
                    c.drawPath(path, stroke);
                    c.drawLine(16.4f, 16.5f, 20.6f, 16.5f, stroke);
                    break;
                case ICON_THEME:
                    oval.set(4f, 4f, 20f, 20f);
                    c.drawCircle(12f, 12f, 8f, stroke);
                    c.drawArc(oval, 90f, 180f, true, fill);
                    break;
                case ICON_BOOKMARK:
                    path.moveTo(7f, 4f); path.lineTo(17f, 4f); path.lineTo(17f, 20f);
                    path.lineTo(12f, 16f); path.lineTo(7f, 20f); path.close();
                    c.drawPath(path, stroke);
                    break;
                case ICON_PREVIOUS:
                    path.moveTo(14.5f, 5f); path.lineTo(7.5f, 12f); path.lineTo(14.5f, 19f);
                    c.drawPath(path, stroke);
                    break;
                default:
                    path.moveTo(9.5f, 5f); path.lineTo(16.5f, 12f); path.lineTo(9.5f, 19f);
                    c.drawPath(path, stroke);
                    break;
            }
            c.restore();
        }
    }
}
