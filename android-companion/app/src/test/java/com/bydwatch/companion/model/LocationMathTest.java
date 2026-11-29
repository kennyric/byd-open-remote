package com.bydwatch.companion.model;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class LocationMathTest {

    @Test
    public void compassPointNamesTheEightCardinals() {
        assertEquals("N", LocationMath.compassPoint(0));
        assertEquals("NE", LocationMath.compassPoint(45));
        assertEquals("E", LocationMath.compassPoint(90));
        assertEquals("SW", LocationMath.compassPoint(202.5));
        assertEquals("S", LocationMath.compassPoint(195.9));
        assertEquals("W", LocationMath.compassPoint(270));
        assertEquals("N", LocationMath.compassPoint(350));
    }

    @Test
    public void shortestAngleDeltaTurnsAcrossNorth() {
        assertEquals(20d, LocationMath.shortestAngleDelta(350d, 10d), 1e-9);
        assertEquals(-20d, LocationMath.shortestAngleDelta(10d, 350d), 1e-9);
        assertEquals(90d, LocationMath.shortestAngleDelta(0d, 90d), 1e-9);
        assertEquals(-90d, LocationMath.shortestAngleDelta(0d, 270d), 1e-9);
        assertEquals(0d, LocationMath.shortestAngleDelta(45d, 45d), 1e-9);
    }

    @Test
    public void shortestAngleDeltaAlwaysDescribesTheSameHeading() {
        for (double from = 0d; from < 360d; from += 7d) {
            for (double to = 0d; to < 360d; to += 11d) {
                double delta = LocationMath.shortestAngleDelta(from, to);
                assertTrue("delta out of range: " + delta, delta >= -180d && delta <= 180d);
                double landed = ((from + delta) % 360d + 360d) % 360d;
                double expected = ((to % 360d) + 360d) % 360d;
                assertEquals("from " + from + " to " + to, expected, landed, 1e-9);
            }
        }
    }

    @Test
    public void smoothHeadingTakesAFractionOfTheShortestTurn() {
        // 350° → 10° is a +20° turn, so a quarter of it lands on 355°.
        assertEquals(355d, LocationMath.smoothHeading(350d, 10d, 0.25d, 180d), 1e-9);
        assertEquals(5d, LocationMath.smoothHeading(10d, 350d, 0.25d, 180d), 1e-9);
    }

    @Test
    public void smoothHeadingCapsTheTurnPerStep() {
        assertEquals(10d, LocationMath.smoothHeading(0d, 90d, 1d, 10d), 1e-9);
        assertEquals(350d, LocationMath.smoothHeading(0d, 270d, 1d, 10d), 1e-9);
    }

    @Test
    public void smoothHeadingNormalisesIntoZeroToThreeSixty() {
        double heading = LocationMath.smoothHeading(0d, -10d, 1d, 180d);

        assertEquals(350d, heading, 1e-9);
        assertTrue("heading must stay wrapped, was " + heading, heading >= 0d && heading < 360d);
    }

    @Test
    public void smoothHeadingConvergesOnTheTarget() {
        double heading = 0d;
        for (int step = 0; step < 200; step++) {
            heading = LocationMath.smoothHeading(heading, 270d, 0.25d, 10d);
        }

        assertEquals(270d, heading, 0.5d);
    }
}
