package com.quietreader.app;

/** Responsive, allocation-free cover grid geometry. All values are pixels. */
final class ShelfGridModel {
    int columns, rows;
    float left, top, gap, coverWidth, coverHeight, rowHeight, maxScroll;
    /** Lowest pixel the covers may use: the viewport height minus the host's bottom chrome. */
    float bottom;

    void configure(int count, float width, float height, float density) {
        configure(count, width, height, density, 0f, 0f);
    }

    /**
     * {@code topInset} and {@code bottomInset} are the host chrome above and below the grid (px).
     * The first row starts below the top inset and the last row can scroll up to the bottom inset,
     * so neither is covered. With both at 0 the original 94dp top margin applies.
     */
    void configure(int count, float width, float height, float density, float topInset, float bottomInset) {
        float d = density > 0f ? density : 1f;
        gap = 22f * d;
        top = Math.max(94f * d, Math.max(0f, topInset) + 12f * d);
        bottom = height - Math.max(0f, bottomInset);
        float available = Math.max(1f, width - 48f * d);
        columns = Math.max(1, Math.min(6, (int) ((available + gap) / (100f * d + gap))));
        coverWidth = Math.max(1f, Math.min(148f * d, (available - gap * (columns - 1)) / columns));
        coverHeight = coverWidth * 1.4667f;
        rowHeight = coverHeight + 68f * d;
        left = (width - columns * coverWidth - (columns - 1) * gap) * .5f;
        rows = (Math.max(0, count) + columns - 1) / columns;
        maxScroll = rows == 0 ? 0f : Math.max(0f, top + rows * rowHeight + 12f * d - bottom);
    }

    float x(int index) { return left + (index % columns) * (coverWidth + gap); }
    float y(int index, float scroll) { return top + (index / columns) * rowHeight - scroll; }
    float clamp(float scroll) { return Math.max(0f, Math.min(maxScroll, scroll)); }

    int hit(float x, float y, float scroll, int count) {
        int column = (int) Math.floor((x - left) / (coverWidth + gap));
        int row = (int) Math.floor((y + scroll - top) / rowHeight);
        if (column < 0 || column >= columns || row < 0) return -1;
        int index = row * columns + column;
        if (index >= count || x > x(index) + coverWidth || y > y(index, scroll) + coverHeight) return -1;
        return index;
    }
}
