package com.quietreader.app;

/** Responsive, allocation-free cover grid geometry. All values are pixels. */
final class ShelfGridModel {
    int columns, rows;
    float left, top, gap, coverWidth, coverHeight, rowHeight, maxScroll;

    void configure(int count, float width, float height, float density) {
        float d = density > 0f ? density : 1f;
        gap = 22f * d;
        top = 94f * d;
        float available = Math.max(1f, width - 48f * d);
        columns = Math.max(1, Math.min(6, (int) ((available + gap) / (100f * d + gap))));
        coverWidth = Math.max(1f, Math.min(148f * d, (available - gap * (columns - 1)) / columns));
        coverHeight = coverWidth * 1.4667f;
        rowHeight = coverHeight + 68f * d;
        left = (width - columns * coverWidth - (columns - 1) * gap) * .5f;
        rows = (Math.max(0, count) + columns - 1) / columns;
        maxScroll = rows == 0 ? 0f : Math.max(0f, top + rows * rowHeight + 12f * d - height);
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
