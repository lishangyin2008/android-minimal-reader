package com.quietreader.app;

import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import java.util.ArrayList;
import java.util.List;

/** Computes page start offsets without laying out the whole book at once. */
final class PageLayoutEngine {
    static final class Result {
        final List<Integer> starts;
        final float lineHeight;

        Result(List<Integer> starts, float lineHeight) {
            this.starts = starts;
            this.lineHeight = lineHeight;
        }
    }

    private PageLayoutEngine() {}

    static Result paginate(CharSequence text, TextPaint paint, int width, int height,
                           float lineSpacingMultiplier, float lineSpacingExtra) {
        List<Integer> starts = new ArrayList<>();
        if (text.length() == 0 || width <= 0 || height <= 0) {
            starts.add(0);
            return new Result(starts, Math.max(1f, paint.getFontSpacing()));
        }

        TextPaint localPaint = new TextPaint(paint);
        PaintMetrics metrics = measureLine(localPaint, lineSpacingMultiplier, lineSpacingExtra);
        int linesPerPage = Math.max(1, (int)Math.floor(height / metrics.height));
        int start = 0;
        starts.add(0);
        while (start < text.length()) {
            int candidateEnd = Math.min(text.length(), start + 4096);
            StaticLayout layout = layout(text, localPaint, start, candidateEnd,
                    width, lineSpacingMultiplier, lineSpacingExtra);
            while (layout.getLineCount() <= linesPerPage && candidateEnd < text.length()) {
                candidateEnd = Math.min(text.length(), candidateEnd + 4096);
                layout = layout(text, localPaint, start, candidateEnd,
                        width, lineSpacingMultiplier, lineSpacingExtra);
            }
            int end;
            if (layout.getLineCount() <= linesPerPage) {
                end = candidateEnd;
            } else {
                end = start + layout.getLineEnd(linesPerPage - 1);
            }
            if (end <= start) end = Math.min(text.length(), start + 1);
            start = end;
            if (start < text.length()) starts.add(start);
        }
        return new Result(starts, metrics.height);
    }

    static StaticLayout pageLayout(CharSequence text, TextPaint paint, int start, int end,
                                   int width, float lineSpacingMultiplier,
                                   float lineSpacingExtra) {
        return layout(text, paint, start, end, width, lineSpacingMultiplier,
                lineSpacingExtra);
    }

    private static StaticLayout layout(CharSequence text, TextPaint paint, int start,
                                       int end, int width, float spacingMultiplier,
                                       float spacingExtra) {
        return new StaticLayout(text, start, end, paint, width, Layout.Alignment.ALIGN_NORMAL,
                spacingMultiplier, spacingExtra, false);
    }

    private static PaintMetrics measureLine(TextPaint paint, float multiplier, float extra) {
        android.graphics.Paint.FontMetrics metrics = paint.getFontMetrics();
        return new PaintMetrics((metrics.descent - metrics.ascent) * multiplier + extra);
    }

    private static final class PaintMetrics {
        final float height;

        PaintMetrics(float height) {
            this.height = height;
        }
    }
}
