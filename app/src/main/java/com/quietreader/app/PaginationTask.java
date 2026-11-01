package com.quietreader.app;

import android.os.Handler;
import android.os.Looper;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Computes page start offsets from the beginning of the book on a background thread.
 * Delivers one partial result as soon as the page containing {@code target} is known, then the
 * complete result. Results are dropped when the shared generation counter has moved on.
 */
final class PaginationTask implements Runnable {
    interface Callback {
        /** Called on the main thread. {@code starts[0..count)} are consecutive page starts from offset 0. */
        void onPages(int[] starts, int count, boolean complete);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final String text;
    private final PageLayout layout;
    private final int target;
    private final AtomicInteger generation;
    private final int mine;
    private final Callback callback;

    PaginationTask(String text, PageLayout layout, int target, AtomicInteger generation, int mine, Callback callback) {
        this.text = text; this.layout = layout; this.target = target;
        this.generation = generation; this.mine = mine; this.callback = callback;
    }

    @Override public void run() {
        int n = text.length(), count = 0, pos = 0;
        int[] starts = new int[256];
        boolean partialSent = false;
        while (pos < n) {
            if (stale()) return;
            if (count == starts.length) starts = Arrays.copyOf(starts, count * 2);
            starts[count++] = pos;
            layout.layout(text, pos);
            pos = layout.pageEnd;
            if (!partialSent && pos > target) {
                partialSent = true;
                int known = pos < n ? count + 1 : count; // the next page start is already known
                int[] snapshot = Arrays.copyOf(starts, Math.max(known, 1));
                if (known > count) snapshot[count] = pos;
                deliver(snapshot, known, pos >= n);
            }
        }
        if (count == 0) starts[count++] = 0;
        if (stale()) return;
        deliver(Arrays.copyOf(starts, count), count, true);
    }

    private boolean stale() { return generation.get() != mine; }

    private void deliver(int[] starts, int count, boolean complete) {
        MAIN.post(() -> { if (!stale()) callback.onPages(starts, count, complete); });
    }
}
