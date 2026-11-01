package com.quietreader.app;

/** Display and state data for one book. Pure data: never holds a Context. */
final class Book {
    final long id;
    final String title, author;
    /** Non-whitespace characters of the parsed text ({@link TxtBook#readableChars}). */
    final int chars;
    /** Last reading character offset; 0 when never read. */
    final int lastOffset;
    /** Milliseconds since epoch of the last read; 0 when never read. */
    final long lastReadAt;

    Book(long id, String title, String author, int chars, int lastOffset, long lastReadAt) {
        this.id = id;
        this.title = title;
        this.author = author;
        this.chars = chars;
        this.lastOffset = lastOffset;
        this.lastReadAt = lastReadAt;
    }
}
