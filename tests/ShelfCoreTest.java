package com.quietreader.app;

/**
 * Direction-lock and tap-policy checks for the archive shelf. Geometry/motion maths now live in
 * ShelfWaveModelTest and ShelfWaveScrollerTest.
 */
public final class ShelfCoreTest {
    private static int checks;

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static void near(float actual, float expected, float tolerance, String message) {
        check(Math.abs(actual - expected) <= tolerance,
                message + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) {
        directionLock();
        tapPolicy();
        System.out.println("PASS: " + checks + " shelf core checks");
    }

    private static void directionLock() {
        ShelfGesture gesture = new ShelfGesture(8, 1);
        gesture.begin(0, 0);
        check(gesture.move(90, 60) == ShelfGesture.State.HORIZONTAL,
                "slightly diagonal selection locks horizontal");
        check(!gesture.shouldClose(), "horizontal drag cannot close shelf");
        check(gesture.move(90, 120) == ShelfGesture.State.HORIZONTAL,
                "horizontal lock never flips to vertical");

        gesture.begin(0, 0);
        check(gesture.move(8, 8) == ShelfGesture.State.UNDECIDED,
                "ambiguous diagonal waits for intent");
        check(gesture.move(30, 10) == ShelfGesture.State.HORIZONTAL,
                "later horizontal dominance locks selection");
        near(gesture.horizontalTravel(40), 10, 0, "drag starts at lock point without a jump");

        gesture.begin(0, 0);
        check(gesture.move(4, 10) == ShelfGesture.State.VERTICAL_CLOSE,
                "clear downward intent locks close gesture");
        check(!gesture.shouldClose(), "short downward move does not close");
        gesture.move(4, 59.9f);
        check(!gesture.shouldClose(), "close threshold is not rounded down");
        gesture.move(4, 60.1f);
        check(gesture.shouldClose(), "deliberate 60dp pull closes shelf");
        check(gesture.move(200, 70) == ShelfGesture.State.VERTICAL_CLOSE,
                "vertical lock never flips to horizontal");

        gesture.begin(0, 0);
        gesture.move(2, -80);
        check(gesture.state() == ShelfGesture.State.UNDECIDED,
                "upward motion never enters vertical-close state");
        check(!gesture.shouldClose(), "upward motion cannot close shelf");

        gesture.begin(0, 0);
        gesture.move(3, 3);
        check(gesture.isTap(), "movement within slop remains a tap");
        gesture.move(20, 20);
        check(!gesture.isTap(), "large ambiguous movement is not a tap");
        gesture.cancel();
        check(!gesture.isActive() && !gesture.shouldClose(), "cancel consumes the gesture");
    }

    private static void tapPolicy() {
        check(!ShelfTapPolicy.shouldOpen(2, 1, true),
                "non-centred book first tap only selects");
        check(!ShelfTapPolicy.shouldOpen(1, 1, false),
                "tap during settling never opens");
        check(!ShelfTapPolicy.shouldOpen(-1, 1, true),
                "backdrop tap never opens");
        check(ShelfTapPolicy.shouldOpen(1, 1, true),
                "already-centred settled book opens on the next tap");
    }
}
