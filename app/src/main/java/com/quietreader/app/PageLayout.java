package com.quietreader.app;

import android.graphics.Paint;

/**
 * Lays out the lines of one page starting at a text offset. The reader view and the background
 * paginator share this class, so page boundaries and drawn pages always agree.
 * Instances hold scratch state and a Paint: use one per thread.
 */
final class PageLayout {
    private static final int MAX_LINE_CHARS = 256;
    private static final String NO_LINE_START = "，。、；：！？）》」』】〕…,.;:!?)]}%”’";
    private static final String NO_LINE_END = "（《「『【〔“‘([{";

    private final Paint paint;
    private final float width, height, lineHeight, paragraphGap, baselineOffset;
    private final int capacity;
    /** Result of the last {@link #layout}: line ranges (excluding '\n'), baselines relative to the page top. */
    final int[] starts, ends;
    final float[] baselines;
    int count, pageEnd;

    PageLayout(Paint paint, float width, float height, float lineHeight, float paragraphGap, float baselineOffset) {
        this.paint = paint; this.width = width; this.height = height;
        this.lineHeight = lineHeight; this.paragraphGap = paragraphGap; this.baselineOffset = baselineOffset;
        capacity = Math.max(1, (int) (height / lineHeight) + 1);
        starts = new int[capacity]; ends = new int[capacity]; baselines = new float[capacity];
    }

    /** Fills {@link #starts}/{@link #ends}/{@link #baselines} for the page that begins at {@code start}. */
    void layout(String text, int start) {
        int n = text.length(), pos = start;
        float y = 0;
        count = 0;
        while (pos < n && count < capacity) {
            float gap = (count > 0 && text.charAt(pos - 1) == '\n') ? paragraphGap : 0;
            if (count > 0 && y + gap + lineHeight > height + 0.01f) break;
            int newline = text.indexOf('\n', pos);
            if (newline < 0) newline = n;
            int end = newline == pos ? pos : breakLine(text, pos, newline);
            starts[count] = pos; ends[count] = end; baselines[count] = y + gap + baselineOffset;
            y += gap + lineHeight; count++;
            pos = end == newline ? Math.min(n, newline + 1) : end;
        }
        pageEnd = pos;
    }

    private int breakLine(String text, int pos, int newline) {
        int limit = Math.min(newline, pos + MAX_LINE_CHARS);
        int end = pos + Math.max(1, paint.breakText(text, pos, limit, true, width, null));
        if (end >= newline) return newline;
        // Basic kinsoku: no closing punctuation at line start, no opening punctuation at line end.
        while (end - 1 > pos && NO_LINE_START.indexOf(text.charAt(end)) >= 0) end--;
        while (end - 1 > pos && NO_LINE_END.indexOf(text.charAt(end - 1)) >= 0) end--;
        // Never end a line between the two halves of a surrogate pair; keep at least one whole code point.
        if (Character.isLowSurrogate(text.charAt(end))) end--;
        return Math.max(end, pos + Character.charCount(text.codePointAt(pos)));
    }
}
