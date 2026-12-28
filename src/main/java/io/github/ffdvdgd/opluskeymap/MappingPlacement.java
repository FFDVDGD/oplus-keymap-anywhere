package io.github.ffdvdgd.opluskeymap;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import static io.github.ffdvdgd.opluskeymap.DirectionalWheel.Point;

/** Editor pixel coordinates, with the new control anchored at its top left. */
final class MappingPlacement {
    private record Box(int left, int top, int right, int bottom) {}

    private final List<Box> occupied = new ArrayList<>();
    private final int width, height, gap;

    MappingPlacement(int width, int height, int gap) {
        this.width = width;
        this.height = height;
        this.gap = gap;
    }

    void avoid(float left, float top, float right, float bottom) {
        occupied.add(new Box((int) Math.floor(left), (int) Math.floor(top),
                (int) Math.ceil(right), (int) Math.ceil(bottom)));
    }

    Point find(int x, int y, int w, int h, int insetX, int insetY) {
        int maxX = width - insetX - w, maxY = height - insetY - h;
        if (maxX < insetX || maxY < insetY) return new Point(x, y);
        int bestX = x, bestY = y;
        // The nearest free rectangle either keeps each preferred coordinate or rests
        // against an obstacle or the screen edge. Try a small gap before a tight fit.
        for (int padding : new int[] {gap, 0}) {
            TreeSet<Integer> xs = new TreeSet<>(List.of(insetX, maxX, x));
            TreeSet<Integer> ys = new TreeSet<>(List.of(insetY, maxY, y));
            for (Box box : occupied) {
                xs.add(box.left - w - padding);
                xs.add(box.right + padding);
                ys.add(box.top - h - padding);
                ys.add(box.bottom + padding);
            }
            long leastOverlap = Long.MAX_VALUE, nearest = Long.MAX_VALUE;
            for (int left : xs.subSet(insetX, true, maxX, true)) {
                for (int top : ys.subSet(insetY, true, maxY, true)) {
                    long dx = left - x, dy = top - y, distance = dx * dx + dy * dy;
                    if (leastOverlap == 0 && distance >= nearest) continue;
                    long overlap = 0;
                    for (Box box : occupied) {
                        int sw = Math.min(left + w, box.right + padding) - Math.max(left, box.left - padding);
                        int sh = Math.min(top + h, box.bottom + padding) - Math.max(top, box.top - padding);
                        if (sw > 0 && sh > 0) overlap += (long) sw * sh;
                        if (overlap > leastOverlap) break;
                    }
                    if (overlap < leastOverlap || (overlap == leastOverlap && distance < nearest)) {
                        leastOverlap = overlap;
                        nearest = distance;
                        bestX = left;
                        bestY = top;
                    }
                }
            }
            if (leastOverlap == 0) break;
        }
        return new Point(bestX, bestY);
    }
}
