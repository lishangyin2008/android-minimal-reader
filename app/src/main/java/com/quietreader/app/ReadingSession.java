package com.quietreader.app;

/**
 * Foreground reading timer. Pure Java, no Android types, and the clock is injectable so the
 * accumulation rules can be unit-tested on a plain JVM.
 *
 * <p>Rules: only the time between {@link #resume()} and {@link #pause()} is counted, resume and
 * pause are idempotent (a repeated call never counts time twice), and {@link #drain()} hands the
 * accumulated milliseconds to the caller exactly once. Nothing here talks to storage, so the
 * owning Activity decides when to write {@link BookStore#addReadingTime(long, long)}.
 *
 * <p>Every measurement reads the clock exactly once: the same reading is used both to compute the
 * elapsed span and to rebase it. Reading twice (once for the total, once for the new mark) would
 * silently drop everything that passes between the two reads, so a session flushed often would
 * systematically under-report.
 *
 * <p>Wiring in MainActivity (foreground only, never background):
 * <pre>
 * // open book / reader becomes visible
 * session.resume();
 * // onPause / onStop, and when leaving the reader
 * long millis = session.pauseAndDrain();
 * if (millis &gt; 0) io.execute(() -&gt; store.addReadingTime(book.id, millis));
 * // switching books: flush the old book first, then resume for the new one
 * long millis = session.drain();               // safe while still running: no time is lost
 * if (millis &gt; 0) io.execute(() -&gt; store.addReadingTime(oldBook.id, millis));
 * session.resume();
 * </pre>
 * Because the timer is monotonic, a wall-clock jump (timezone, NTP, user edit) cannot add or
 * remove reading time, and because the Activity pauses on lifecycle stop, screen-off and
 * background time are never counted.
 */
final class ReadingSession {
    /** Monotonic millisecond source. Implementations must not go backwards. */
    interface Clock {
        long nowMillis();
    }

    /** Default clock: {@link System#nanoTime()} converted to milliseconds, immune to clock changes. */
    static final Clock SYSTEM_CLOCK = new Clock() {
        @Override public long nowMillis() {
            return System.nanoTime() / 1_000_000L;
        }
    };

    private final Clock clock;
    private boolean running;
    /** Clock reading when the open segment started. */
    private long segmentStart;
    /** Closed segments waiting to be drained. */
    private long pending;

    ReadingSession() {
        this(SYSTEM_CLOCK);
    }

    ReadingSession(Clock clock) {
        this.clock = clock == null ? SYSTEM_CLOCK : clock;
    }

    /** Starts the timer, or keeps it running without restarting the segment when already running. */
    void resume() {
        if (running) return;
        running = true;
        segmentStart = clock.nowMillis();
    }

    /** Stops the timer and folds the open segment into the pending total. Idempotent. */
    void pause() {
        if (!running) return;
        fold();
        running = false;
    }

    boolean isRunning() {
        return running;
    }

    /** Milliseconds accumulated and not yet drained, including the segment still running. */
    long pending() {
        long total = pending;
        if (running) total += elapsedSince(clock.nowMillis());
        return total < 0 ? 0 : total;
    }

    /**
     * Returns every accumulated millisecond and zeroes the accumulator. Safe to call while
     * running: the open segment is banked and the mark is rebased from the same clock reading that
     * measured it, so no millisecond falls between two reads. Repeated calls without elapsed time
     * return 0.
     */
    long drain() {
        if (!running) {
            long total = pending;
            pending = 0;
            return total < 0 ? 0 : total;
        }
        long now = clock.nowMillis(); // one read: it both measures this segment and starts the next
        long total = pending + elapsedSince(now);
        pending = 0;
        segmentStart = now;
        return total < 0 ? 0 : total;
    }

    /** {@link #pause()} plus {@link #drain()}: what the Activity calls when the reader leaves. */
    long pauseAndDrain() {
        pause();
        return drain();
    }

    /** Forgets accumulated time without returning it; the running state is preserved. */
    void reset() {
        pending = 0;
        if (running) segmentStart = clock.nowMillis();
    }

    private long elapsedSince(long now) {
        long delta = now - segmentStart;
        return delta > 0 ? delta : 0;
    }

    /** Adds the open segment to the pending total and rebases both from a single clock reading. */
    private void fold() {
        long now = clock.nowMillis();
        pending += elapsedSince(now);
        segmentStart = now;
    }
}
