package com.quietreader.app;

/**
 * Pure direction-lock policy for the shelf. Coordinates are pixels. Once a direction is locked it
 * never changes; ambiguous movement stays UNDECIDED and can never close the shelf.
 */
final class ShelfGesture {
    enum State { UNDECIDED, HORIZONTAL, VERTICAL_CLOSE }

    static final float LOCK_SLOP_DP = 8f, CLOSE_DISTANCE_DP = 60f;
    static final float HORIZONTAL_RATIO = 1.15f, VERTICAL_RATIO = 1.25f;

    private final float slop, closeDistance;
    private State state = State.UNDECIDED;
    private float startX, startY, lockX, dx, dy, maxTravel;
    private boolean active;

    ShelfGesture(float touchSlopPx, float density) {
        slop = Math.max(touchSlopPx, LOCK_SLOP_DP * density);
        closeDistance = CLOSE_DISTANCE_DP * density;
    }

    void begin(float x, float y) {
        startX = x; startY = y; lockX = x;
        dx = 0; dy = 0; maxTravel = 0;
        state = State.UNDECIDED;
        active = true;
    }

    State move(float x, float y) {
        if (!active) return state;
        dx = x - startX; dy = y - startY;
        maxTravel = Math.max(maxTravel, Math.max(Math.abs(dx), Math.abs(dy)));
        if (state == State.UNDECIDED) {
            float ax = Math.abs(dx), ay = Math.abs(dy);
            if (ax >= slop && ax >= HORIZONTAL_RATIO * ay) { state = State.HORIZONTAL; lockX = x; }
            else if (dy >= slop && dy >= VERTICAL_RATIO * ax) state = State.VERTICAL_CLOSE;
        }
        return state;
    }

    State state() { return state; }
    boolean isActive() { return active; }
    /** Horizontal travel since the direction locked, so the row does not jump by the slop. */
    float horizontalTravel(float x) { return x - lockX; }
    float dy() { return dy; }

    /** A tap never left the slop box in any direction and never locked. */
    boolean isTap() { return active && state == State.UNDECIDED && maxTravel < slop; }

    /** Close commits only from a locked downward gesture that is still pulled far enough. */
    boolean shouldClose() { return active && state == State.VERTICAL_CLOSE && dy >= closeDistance; }

    void cancel() { active = false; state = State.UNDECIDED; dx = 0; dy = 0; maxTravel = 0; }
}
