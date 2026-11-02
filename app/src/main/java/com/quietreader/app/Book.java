package com.quietreader.app;

/** Display and state data for one book. Pure data: never holds a Context. */
final class Book {
    /** Group id of the built-in "未分组" bucket; a book always belongs to exactly one group. */
    static final long UNGROUPED = 0L;

    final long id;
    final String title, author;
    /** Non-whitespace characters of the parsed text ({@link TxtBook#readableChars}). */
    final int chars;
    /** Last reading character offset; 0 when never read. */
    final int lastOffset;
    /** Milliseconds since epoch of the last read; 0 when never read. */
    final long lastReadAt;
    /** Owning shelf group; {@link #UNGROUPED} for the built-in bucket. Never a dangling id. */
    final long groupId;
    /** Foreground reading time summed over every session, in milliseconds; 0 when never read. */
    final long readingMillis;
    /** Chapters detected in the body text; 0 when the text has no headings (shown as unknown). */
    final int chapterCount;
    /** 1-based chapter that holds {@link #lastOffset}; 0 when unread or the text has no chapters. */
    final int currentChapter;

    /**
     * Legacy six-argument shape, kept so older call sites and rows keep compiling and reading:
     * the book simply starts in the ungrouped bucket with no reading time and no chapter stats.
     */
    Book(long id, String title, String author, int chars, int lastOffset, long lastReadAt) {
        this(id, title, author, chars, lastOffset, lastReadAt, UNGROUPED, 0L, 0, 0);
    }

    Book(long id, String title, String author, int chars, int lastOffset, long lastReadAt,
         long groupId, long readingMillis, int chapterCount, int currentChapter) {
        this.id = id;
        this.title = title == null ? "" : title;
        this.author = author == null ? "" : author;
        this.chars = Math.max(0, chars);
        this.lastOffset = Math.max(0, lastOffset);
        this.lastReadAt = Math.max(0L, lastReadAt);
        this.groupId = Math.max(UNGROUPED, groupId);
        this.readingMillis = Math.max(0L, readingMillis);
        this.chapterCount = Math.max(0, chapterCount);
        // A chapter index without chapters is meaningless; otherwise it always sits inside 0..count.
        this.currentChapter = this.chapterCount == 0
                ? 0 : Math.max(0, Math.min(this.chapterCount, currentChapter));
    }

    /** True when the book sits in the built-in bucket rather than a user group. */
    boolean isUngrouped() {
        return groupId == UNGROUPED;
    }

    /**
     * Reading progress as 0..1 for a body of {@code textLength} characters. Callers pass the length
     * of the parsed text they displayed, because {@link #lastOffset} indexes that text, not {@link #chars}.
     */
    float fraction(int textLength) {
        if (textLength <= 0 || lastOffset <= 0) return 0f;
        float value = (float) lastOffset / (float) textLength;
        return value >= 1f ? 1f : value;
    }

    /** {@link #fraction(int)} rounded down to whole percent, 0..100. */
    int percent(int textLength) {
        return (int) Math.floor(fraction(textLength) * 100f);
    }

    @Override public String toString() {
        return "Book{id=" + id + ", title=" + title + ", group=" + groupId
                + ", readingMillis=" + readingMillis + ", chapter=" + currentChapter + "/" + chapterCount + '}';
    }
}
