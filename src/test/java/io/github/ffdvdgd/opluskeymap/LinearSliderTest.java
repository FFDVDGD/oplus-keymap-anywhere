package io.github.ffdvdgd.opluskeymap;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static io.github.ffdvdgd.opluskeymap.DirectionalWheel.Point;
import static org.junit.Assert.*;

public class LinearSliderTest {
    private final Touches touches = new Touches();
    private final LinearSlider slider = new LinearSlider(-3000, new Point(10, 200),
            new Point(110, 0), 10, 1000, touches);

    @Test
    public void tapsStartAtRememberedPositionAndIgnoreRepeats() throws Exception {
        assertTrue(slider.isIdle());
        slider.key(true, true, 32, 0);
        assertEquals(32, touches.key);
        slider.key(true, true, 32, 50);
        slider.key(true, false, 32, 100);
        slider.key(true, false, 32, 110);
        assertTrue(slider.isIdle());
        assertFalse(slider.tick(500));
        slider.key(false, true, 31, 600);
        assertEquals(31, touches.key);
        assertFalse(slider.needsTick());
        slider.key(false, false, 31, 650);
        assertEquals(List.of(new Point(0, 10), new Point(20, 20),
                new Point(20, 20), new Point(0, 10)), touches.points);
        assertEquals(List.of(false, false), touches.releases);
    }

    @Test
    public void wheelUsesTapStepForEachNotchAndReleasesImmediately() throws Exception {
        slider.scroll(true, 3, 0);
        assertPosition(30);
        assertTrue(slider.isIdle());
        slider.scroll(false, 0.5f, 10);
        assertPosition(25);
        assertEquals(60, touches.points.get(2).x(), 0.001f);
        assertEquals(40, touches.points.get(2).y(), 0.001f);
        slider.scroll(false, 5, 15);
        assertPosition(0);
        assertFalse(slider.tick(500));
        assertTrue(slider.isIdle());
        assertEquals(List.of(false, false, false), touches.releases);
    }

    @Test
    public void wheelNudgesHeldKeyWithoutReplacingContactOrCatchingUpAtLimit() throws Exception {
        slider.key(true, true, 32, 0);
        Object contact = touches.active;
        assertFalse(slider.tick(1200));
        slider.scroll(false, 2, 5000);
        assertPosition(80);
        assertTrue(slider.tick(5050));
        assertPosition(85);
        assertSame(contact, touches.active);
        slider.key(true, false, 32, 5070);
        assertPosition(87);
        assertEquals(List.of(false), touches.releases);
    }

    @Test
    public void holdUsesElapsedTimeAndStopsSchedulingAtBothEnds() throws Exception {
        slider.key(true, true, 32, 1000);
        assertTrue(slider.needsTick());
        assertTrue(slider.tick(1140));
        assertPosition(10);
        assertTrue(slider.tick(1390));
        assertPosition(35);
        assertTrue(slider.tick(1450));
        assertPosition(41);
        assertFalse(slider.tick(2300));
        assertPosition(100);
        assertFalse(slider.isIdle());
        slider.key(true, false, 32, 2400);
        slider.key(false, true, 31, 2500);
        assertPosition(90);
        assertFalse(slider.tick(4000));
        assertPosition(0);
        slider.key(false, false, 31, 4100);
        assertTrue(slider.isIdle());
    }

    @Test
    public void oppositeKeysPauseThenReverseImmediatelyOnSameContact() throws Exception {
        slider.key(true, true, 32, 0);
        Object contact = touches.active;
        slider.key(false, true, 31, 340);
        assertPosition(30);
        assertFalse(slider.tick(900));
        assertFalse(slider.isIdle());
        slider.key(true, false, 32, 1000);
        assertPosition(30);
        assertTrue(slider.tick(1050));
        assertPosition(25);
        assertSame(contact, touches.active);
        slider.key(false, false, 31, 1080);
        assertPosition(22);
        assertEquals(List.of(false), touches.releases);
    }

    @Test
    public void stopClearsBothKeysAndForcesReleaseWithoutLosingPosition() throws Exception {
        slider.key(true, true, 32, 0);
        slider.key(false, true, 31, 50);
        slider.stop();
        slider.stop();
        assertTrue(slider.isIdle());
        assertFalse(slider.tick(500));
        assertEquals(List.of(true), touches.releases);
        slider.key(true, true, 32, 600);
        assertPosition(20);
        Object replacement = new Object();
        touches.active = replacement;
        slider.stop();
        assertSame(replacement, touches.active);
        assertTrue(slider.isIdle());
    }

    @Test
    public void replacedContactIsNeverMovedOrReleased() throws Exception {
        slider.key(true, true, 32, 0);
        Object replacement = new Object();
        touches.active = replacement;
        assertFalse(slider.tick(200));
        assertFalse(slider.isIdle());
        slider.key(true, false, 32, 300);
        assertTrue(slider.isIdle());
        assertSame(replacement, touches.active);
        assertTrue(touches.releases.isEmpty());
        assertPosition(10);
    }

    private void assertPosition(int percent) {
        Point point = touches.points.getLast();
        assertEquals(percent * 2, point.x(), 0.001f);
        assertEquals(10 + percent, point.y(), 0.001f);
    }

    private static final class Touches implements DirectionalWheel.Backend {
        final List<Point> points = new ArrayList<>();
        final List<Boolean> releases = new ArrayList<>();
        Object active;
        int key;

        public Point convert(Point point) { return new Point(200 - point.y(), point.x()); }
        public Point jitter(Point point) { throw new AssertionError(); }
        public float jitterOffset(float offset) { throw new AssertionError(); }
        public Object down(int pointer, Point point, int key) {
            assertEquals(-3000, pointer);
            assertNull(active);
            this.key = key;
            points.add(point);
            active = new Object();
            return active;
        }
        public boolean alive(Object contact) { return contact != null && contact == active; }
        public void move(Object contact, Point point) {
            assertTrue(alive(contact));
            points.add(point);
        }
        public void up(Object contact, boolean force) {
            assertTrue(alive(contact));
            releases.add(force);
            active = null;
        }
        public void failed(Exception error) { throw new AssertionError(error); }
    }
}
