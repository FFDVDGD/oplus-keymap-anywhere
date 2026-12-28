package io.github.ffdvdgd.opluskeymap;

import org.junit.Test;

import static io.github.ffdvdgd.opluskeymap.DirectionalWheel.Point;
import static org.junit.Assert.assertEquals;

public class MappingPlacementTest {
    @Test
    public void keepsFreeOriginAndFindsNearestGapBetweenMixedSizes() {
        MappingPlacement space = new MappingPlacement(630, 340, 6);
        space.avoid(125, 0, 505, 120);
        assertEquals(new Point(320, 170), space.find(320, 170, 60, 60, 0, 0));
        space.avoid(265, 135, 427, 297);
        assertEquals(new Point(433, 170), space.find(320, 170, 60, 60, 0, 0));
        space.avoid(437, 165, 497, 225);
        // The key on the right rules out the closer edge of the wheel.
        assertEquals(new Point(199, 170), space.find(320, 170, 60, 60, 0, 0));
    }

    @Test
    public void fillsAnExactHoleWithinNativeInsetsBeforeOverlapping() {
        MappingPlacement space = new MappingPlacement(400, 300, 6);
        space.avoid(100, 0, 400, 300);
        space.avoid(0, 110, 100, 300);
        assertEquals(new Point(40, 30), space.find(200, 150, 60, 80, 40, 30));
    }

    @Test
    public void crowdedEditorPicksSmallestOverlapRatherThanReusingCenter() {
        MappingPlacement space = new MappingPlacement(300, 180, 6);
        space.avoid(0, 0, 238, 180);
        assertEquals(new Point(220, 65), space.find(150, 65, 80, 100, 0, 0));
    }
}
