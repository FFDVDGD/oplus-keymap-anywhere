package io.github.ffdvdgd.opluskeymap;

import static io.github.ffdvdgd.opluskeymap.DirectionalWheel.Point;

/** One slider's state, driven by input and frame callbacks under the shared input lock. */
final class LinearSlider {
    private static final int HOLD_MILLIS = 140;
    private final int pointer;
    private final Point minus;
    private final Point plus;
    private final DirectionalWheel.Backend backend;
    // Hundredths of a millisecond of travel keep both tap and elapsed-time deltas exact.
    private final long limit;
    private final long step;
    private long position;
    private long lastMillis;
    private boolean plusDown;
    private boolean minusDown;
    private Point start;
    private Point end;
    private Object contact;

    LinearSlider(int pointer, Point minus, Point plus, int stepPercent, int travelMillis,
            DirectionalWheel.Backend backend) {
        if (travelMillis <= 0) throw new IllegalArgumentException("travelMillis must be positive");
        this.pointer = pointer;
        this.minus = minus;
        this.plus = plus;
        this.backend = backend;
        limit = 100L * travelMillis;
        step = (long) stepPercent * travelMillis;
    }

    void key(boolean increase, boolean down, int keyCode, long nowMillis)
            throws ReflectiveOperationException {
        if ((increase ? plusDown : minusDown) == down) return;
        // Account for the interval since the last frame before pausing or releasing.
        tick(nowMillis);
        if (increase) plusDown = down;
        else minusDown = down;

        if (plusDown && minusDown) return;
        if (!plusDown && !minusDown) {
            release(false);
        } else if (!down) {
            // Resume the remaining key without a second tap or another hold delay.
            lastMillis = nowMillis;
        } else {
            press(keyCode);
            lastMillis = nowMillis + HOLD_MILLIS;
            if (alive()) moveBy(increase ? step : -step);
        }
    }

    void scroll(boolean increase, float notches, long nowMillis) throws ReflectiveOperationException {
        if (plusDown && minusDown) return;
        long distance = Math.round(Math.min(limit, step * (double) notches));
        if (distance <= 0) return;
        boolean held = plusDown || minusDown;
        if (held) {
            tick(nowMillis);
            // A held key at the end of the track has no pending frames. Don't replay that idle time.
            lastMillis = Math.max(lastMillis, nowMillis);
        } else {
            press(pointer);
        }
        if (alive()) moveBy(increase ? distance : -distance);
        if (!held) release(false);
    }

    private void press(int keyCode) throws ReflectiveOperationException {
        start = backend.convert(minus);
        end = backend.convert(plus);
        contact = backend.down(pointer, point(position), keyCode);
    }

    boolean tick(long nowMillis) throws ReflectiveOperationException {
        if (!needsTick() || !alive()) return false;
        if (nowMillis > lastMillis) {
            moveBy((nowMillis - lastMillis) * (plusDown ? 100L : -100L));
            lastMillis = nowMillis;
        }
        return needsTick();
    }

    boolean needsTick() {
        return contact != null && plusDown != minusDown && (plusDown ? position < limit : position > 0);
    }

    boolean isIdle() {
        return !plusDown && !minusDown && contact == null;
    }

    void stop() throws ReflectiveOperationException {
        plusDown = minusDown = false;
        release(true);
    }

    private boolean alive() throws ReflectiveOperationException {
        if (contact != null && !backend.alive(contact)) contact = null;
        return contact != null;
    }

    private void release(boolean force) throws ReflectiveOperationException {
        if (alive()) backend.up(contact, force);
        contact = null;
    }

    private void moveBy(long distance) throws ReflectiveOperationException {
        long next = Math.max(0, Math.min(limit, position + distance));
        if (next == position) return;
        try {
            backend.move(contact, point(next));
            position = next;
        } catch (Exception error) {
            backend.failed(error);
            release(true);
        }
    }

    private Point point(long value) {
        float fraction = (float) value / limit;
        return new Point(start.x() + (end.x() - start.x()) * fraction,
                start.y() + (end.y() - start.y()) * fraction);
    }
}
