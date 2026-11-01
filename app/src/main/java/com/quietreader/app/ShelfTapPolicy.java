package com.quietreader.app;

/** Pure policy: a shelf tap opens only a book that was already centred and settled at DOWN. */
final class ShelfTapPolicy {
    private ShelfTapPolicy() { }

    static boolean shouldOpen(int hit, int centred, boolean wasSettled) {
        return hit >= 0 && hit == centred && wasSettled;
    }
}
