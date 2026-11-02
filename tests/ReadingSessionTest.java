package com.quietreader.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Pure-JVM checks for the 1.0 data layer that do not need an Android SDK: reading-session
 * accounting ({@link ReadingSession}), shelf-group name/order rules ({@link ShelfGroup}) and the
 * book fields the shelf corner shows ({@link Book}).
 *
 * <p>The SQLite migration itself can only run on a device or under the Android test runner, so it
 * is not covered here. What is covered is the invariant it has to keep: a book read from an old
 * row (six-argument shape, no group, no stats) still reports its saved offset and timestamp.
 */
public final class ReadingSessionTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void equal(Object actual, Object expected, String message) {
        checks++;
        if (actual == null ? expected != null : !actual.equals(expected)) {
            throw new AssertionError(message + " (expected " + expected + ", got " + actual + ")");
        }
    }

    public static void main(String[] args) {
        sessionTiming();
        sessionFlushOnBookSwitch();
        sessionKeepsTimeBetweenClockReads();
        sessionRobustness();
        groupNames();
        groupOrder();
        bookFields();
        System.out.println("PASS: " + checks + " reading-session / group / book checks");
    }

    // ---------------------------------------------------------------- timing

    /** A controllable monotonic clock: tests advance it by hand, nothing sleeps. */
    private static final class FakeClock implements ReadingSession.Clock {
        long now;

        FakeClock(long start) {
            now = start;
        }

        @Override public long nowMillis() {
            return now;
        }

        void advance(long millis) {
            now += millis;
        }
    }

    /**
     * A clock that spends {@code lag} milliseconds of real time on every single read and then
     * reports the new instant, so two reads never see the same moment. Real clocks behave the same
     * way, just with a lag too small to notice.
     *
     * <p>That is exactly the slice a two-read drain drops: it measures the elapsed span at the
     * first read and rebases the open segment at the second, so everything in between is counted
     * nowhere. With this clock the lost slice becomes visible as a mismatch between what the
     * session handed out and what the clock actually measured.
     */
    private static final class LaggingClock implements ReadingSession.Clock {
        private final long lag;
        private long now;
        private long firstRead;
        private boolean readOnce;

        LaggingClock(long start, long lag) {
            this.now = start;
            this.lag = lag;
        }

        @Override public long nowMillis() {
            now += lag;
            if (!readOnce) {
                readOnce = true;
                firstRead = now;
            }
            return now;
        }

        /** Real time measured from the session's very first clock read up to now. */
        long measuredSinceFirstRead() {
            return now - firstRead;
        }

        /** Lets ordinary reading time pass without a clock read, as between two session calls. */
        void spend(long millis) {
            now += millis;
        }
    }

    private static void sessionTiming() {
        FakeClock clock = new FakeClock(5_000);
        ReadingSession session = new ReadingSession(clock);

        check(!session.isRunning(), "a fresh session is not running");
        equal(session.pending(), 0L, "a fresh session has no pending time");
        equal(session.drain(), 0L, "draining a fresh session yields nothing");

        session.resume();
        check(session.isRunning(), "resume starts the timer");
        clock.advance(1_500);
        equal(session.pending(), 1_500L, "pending time includes the open segment");
        session.pause();
        check(!session.isRunning(), "pause stops the timer");
        equal(session.pending(), 1_500L, "pause banks the open segment");

        clock.advance(60_000); // background / screen off / app in recents
        equal(session.pending(), 1_500L, "time while paused is never counted");

        session.resume();
        clock.advance(500);
        equal(session.pauseAndDrain(), 2_000L, "pauseAndDrain returns both segments once");
        equal(session.drain(), 0L, "draining twice cannot double count");
        clock.advance(10_000);
        equal(session.drain(), 0L, "a paused session keeps accumulating nothing");
    }

    private static void sessionFlushOnBookSwitch() {
        FakeClock clock = new FakeClock(0);
        ReadingSession session = new ReadingSession(clock);

        // Book A: resumed once, drained while still running (the book-switch path).
        session.resume();
        clock.advance(1_200);
        equal(session.drain(), 1_200L, "drain while running hands over book A's time");
        check(session.isRunning(), "draining does not silently stop the session");
        clock.advance(700);
        equal(session.drain(), 700L, "the segment after a drain restarts from the drain moment");
        equal(session.pending(), 0L, "no time is left behind after draining");

        // Book B continues on the same timer without inheriting A's milliseconds.
        clock.advance(300);
        equal(session.drain(), 300L, "book B only gets its own time");
        session.pause();
        clock.advance(9_999);
        equal(session.pauseAndDrain(), 0L, "a paused session contributes nothing further");

        // Repeated lifecycle callbacks must not inflate the total.
        session.resume();
        session.resume();
        session.resume();
        clock.advance(400);
        session.pause();
        session.pause();
        equal(session.pauseAndDrain(), 400L, "repeated resume/pause still counts 400ms once");
    }

    /**
     * Expected: every millisecond the clock measures between resume and the last fold is handed
     * out exactly once, no matter how many times a call reads the clock.
     *
     * <p>Trace with a 40ms read lag and 2000ms + 500ms of actual reading: {@code resume} reads the
     * clock once (mark = 40), the first {@code drain} measures at 2080 and hands out 2040ms, the
     * second measures at 2620 and hands out 540ms, and {@code pauseAndDrain} folds at 2660 for the
     * remaining 40ms - total 2620ms, which is exactly what the clock measured (2660 - 40). The
     * old two-read drain/fold rebased its mark at 80, 120, 1200 and 1280 without ever counting the
     * 40ms gaps in between, so it handed out the same 2620ms while the clock had really measured
     * 2740ms: 120ms of reading time silently disappeared.
     */
    private static void sessionKeepsTimeBetweenClockReads() {
        LaggingClock clock = new LaggingClock(0, 40);
        ReadingSession session = new ReadingSession(clock);

        session.resume();
        clock.spend(2_000);
        long firstFlush = session.drain();
        check(session.isRunning(), "a drain while running rebases the segment instead of stopping it");

        clock.spend(500);
        long secondFlush = session.drain();
        long thirdFlush = session.pauseAndDrain();

        equal(firstFlush + secondFlush + thirdFlush, clock.measuredSinceFirstRead(),
                "every millisecond measured between two clock reads is handed out, never dropped");
        equal(firstFlush + secondFlush + thirdFlush, 2_620L,
                "2000ms + 500ms of reading plus the 40ms each of the three readings cost");
        equal(firstFlush, 2_040L, "the first drain banks the 2000ms reading plus its 40ms clock lag");
        equal(secondFlush, 540L, "the second drain banks 500ms plus its own 40ms clock lag");
        equal(thirdFlush, 40L, "the fold banks exactly the span covered by its single clock read");
    }

    private static void sessionRobustness() {
        FakeClock clock = new FakeClock(1_000);
        ReadingSession session = new ReadingSession(clock);

        // A clock that goes backwards must never produce a negative duration.
        session.resume();
        clock.advance(-500);
        session.pause();
        equal(session.pending(), 0L, "backwards clock yields zero, not negative time");

        session.resume();
        clock.advance(250);
        session.reset();
        equal(session.pending(), 0L, "reset drops pending time");
        check(session.isRunning(), "reset keeps the running state");

        ReadingSession unclocked = new ReadingSession(null);
        check(!unclocked.isRunning(), "null clock falls back to the system clock");
        equal(unclocked.drain(), 0L, "an unused session drains nothing");

        long first = ReadingSession.SYSTEM_CLOCK.nowMillis();
        long second = ReadingSession.SYSTEM_CLOCK.nowMillis();
        check(second >= first, "system clock is monotonic");

        ReadingSession real = new ReadingSession();
        real.resume();
        check(real.isRunning(), "the default constructor produces a usable session");
        real.pause();
        check(real.pending() >= 0, "real elapsed time is never negative");
    }

    // ---------------------------------------------------------------- groups

    private static void groupNames() {
        equal(ShelfGroup.cleanName("  悬疑  "), "悬疑", "names are trimmed");
        equal(ShelfGroup.cleanName("Sci-Fi"), "Sci-Fi", "plain names are accepted");
        equal(ShelfGroup.cleanName(null), null, "a null name is refused");
        equal(ShelfGroup.cleanName(""), null, "an empty name is refused");
        equal(ShelfGroup.cleanName("   "), null, "a whitespace-only name is refused");
        equal(ShelfGroup.cleanName("两\n行"), null, "newlines are refused");
        equal(ShelfGroup.cleanName("制表\t符"), null, "control characters are refused");
        equal(ShelfGroup.cleanName(ShelfGroup.UNGROUPED_NAME), null,
                "the built-in 未分组 name is reserved");
        equal(ShelfGroup.cleanName(" " + ShelfGroup.UNGROUPED_NAME + " "), null,
                "the reserved name is refused after trimming too");

        char[] longest = new char[ShelfGroup.MAX_NAME_LENGTH];
        Arrays.fill(longest, '长');
        equal(ShelfGroup.cleanName(new String(longest)), new String(longest),
                "a name at the length limit is accepted");
        char[] tooLong = new char[ShelfGroup.MAX_NAME_LENGTH + 1];
        Arrays.fill(tooLong, '长');
        equal(ShelfGroup.cleanName(new String(tooLong)), null, "a name past the limit is refused");

        check(ShelfGroup.sameName(" Sci-Fi ", "sci-fi"), "duplicate detection ignores case and padding");
        check(ShelfGroup.sameName("悬疑", "悬疑"), "identical names match");
        check(!ShelfGroup.sameName("悬疑", "科幻"), "different names do not match");
        check(!ShelfGroup.sameName(null, "悬疑"), "a null name never matches");

        ShelfGroup ungrouped = ShelfGroup.ungrouped();
        equal(ungrouped.id, 0L, "the built-in bucket uses id 0");
        equal(ungrouped.name, ShelfGroup.UNGROUPED_NAME, "the built-in bucket is named 未分组");
        equal(ungrouped.order, 0, "the built-in bucket always sits at rail position 0");
        check(ungrouped.isUngrouped(), "the built-in bucket reports itself as ungrouped");
        check(!new ShelfGroup(3, "悬疑", 1).isUngrouped(), "a stored group is not the built-in bucket");
    }

    private static void groupOrder() {
        List<Long> existing = Arrays.asList(1L, 2L, 3L);

        equal(ShelfGroup.planOrder(Arrays.asList(3L, 1L), existing), Arrays.asList(3L, 1L, 2L),
                "listed groups lead in the requested order, leftovers keep their place");
        equal(ShelfGroup.planOrder(Arrays.asList(2L), existing), Arrays.asList(2L, 1L, 3L),
                "a partial reorder keeps the remaining groups behind it");
        equal(ShelfGroup.planOrder(null, existing), existing,
                "a null request leaves the stored order alone");
        equal(ShelfGroup.planOrder(new ArrayList<Long>(), existing), existing,
                "an empty request leaves the stored order alone");
        equal(ShelfGroup.planOrder(Arrays.asList(9L), existing), existing,
                "unknown ids are dropped instead of creating phantom rail slots");
        equal(ShelfGroup.planOrder(Arrays.asList(1L, 1L, 2L), existing), Arrays.asList(1L, 2L, 3L),
                "duplicate requests collapse to one slot each");
        equal(ShelfGroup.planOrder(Arrays.asList(0L, -4L, 2L), existing), Arrays.asList(2L, 1L, 3L),
                "the built-in bucket and negative ids never enter the stored order");
        equal(ShelfGroup.planOrder(Arrays.asList(1L, 2L, 3L), null).size(), 0,
                "a request without stored groups resolves to an empty order, never to invented ids");
        equal(ShelfGroup.planOrder(Arrays.asList(1L), Arrays.asList(1L)).size(), 1,
                "a single group has nothing to swap with");

        List<Long> requested = new ArrayList<>(Arrays.asList(2L, 1L));
        List<Long> stored = new ArrayList<>(existing);
        ShelfGroup.planOrder(requested, stored);
        equal(requested, Arrays.asList(2L, 1L), "the request list is not mutated");
        equal(stored, existing, "the stored list is not mutated");
    }

    // ---------------------------------------------------------------- book

    private static void bookFields() {
        // A row written by schema 1 arrives through the six-argument constructor: progress and
        // timestamp survive, group/statistics fall back to their defaults.
        Book legacy = new Book(7, "旧巷灯火", "顾南", 12_000, 4_321, 1_700_000_000_000L);
        equal(legacy.groupId, 0L, "an old row starts in the ungrouped bucket");
        equal(legacy.readingMillis, 0L, "an old row has no accumulated reading time");
        equal(legacy.chapterCount, 0, "an old row has no chapter count yet");
        equal(legacy.currentChapter, 0, "an old row has no current chapter yet");
        equal(legacy.lastOffset, 4_321, "the legacy constructor keeps the saved offset");
        equal(legacy.lastReadAt, 1_700_000_000_000L, "the legacy constructor keeps the read time");
        check(legacy.isUngrouped(), "an old row reports itself as ungrouped");

        Book grouped = new Book(9, "山海小站", "纸间示例", 20_000, 5_000, 1L, 3L, 45_000L, 6, 2);
        equal(grouped.groupId, 3L, "the full constructor keeps the group");
        equal(grouped.readingMillis, 45_000L, "the full constructor keeps the reading time");
        equal(grouped.chapterCount, 6, "the full constructor keeps the chapter count");
        equal(grouped.currentChapter, 2, "the full constructor keeps the current chapter");

        Book clamped = new Book(1, null, null, -5, -9, -1L, -3L, -7L, 4, 9);
        equal(clamped.groupId, 0L, "a negative group id falls back to the ungrouped bucket");
        equal(clamped.readingMillis, 0L, "a negative reading time is clamped to 0");
        equal(clamped.currentChapter, 4, "a chapter past the total is clamped to the total");
        equal(clamped.title, "", "a null title becomes empty text");
        equal(clamped.author, "", "a null author becomes empty text");

        Book noChapters = new Book(1, "随笔", "某", 100, 10, 0L, 0L, 1_000L, 0, 5);
        equal(noChapters.currentChapter, 0,
                "a book without chapters reports no current chapter, not a phantom one");

        equal(legacy.fraction(0), 0f, "an unknown text length reports no progress");
        equal(legacy.fraction(8_642), 0.5f, "half the text reads as 50%");
        equal(legacy.percent(8_642), 50, "percent is a whole number");
        equal(legacy.percent(4_000), 100, "an offset past the end reports 100%, never more");
        equal(new Book(1, "t", "a", 10, 0, 0L).percent(1_000), 0, "an unread book reports 0%");
        equal(legacy.percent(1_000_000), 0, "a barely started book reports 0%");
    }
}
